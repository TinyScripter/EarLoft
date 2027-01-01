package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.QueueLists
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.data.spoken.PlayingBook
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.dao.StatsDao
import de.kleinabersmart.earloft.core.database.entity.BookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.BookmarkEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.database.entity.PodcastFeedEntity
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.model.FeedTags
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.EpisodeFilter
import de.kleinabersmart.earloft.core.model.FeedQueueMode
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What [SyncApplier.adopt] did. */
data class AdoptResult(
    /** Records of the other side that won and went into the ledger. */
    val adopted: Int,
    /** Of those, applied here. */
    val applied: Int,
    /** Of those, waiting for their subscription or episode. */
    val pending: Int,
)

/**
 * Brings the states of other devices and channels into this device (`sync_konzept.md` 2.5): what wins ([SyncMerge]) goes
 * into the ledger first, marked as pending, then into the tables; whatever has no place yet (subscription not fetched, episode not
 * in the feed yet) stays pending and is retried ([retryPending]). Callers hold [SyncLedger.lock] and have just recorded this
 * device's own changes ([SyncLedger.refreshLocked]), so nothing local is overwritten unrecorded.
 *
 * Every state is written exactly as the record has it, so the next comparison of the ledger finds no difference and nothing bounces
 * back.
 */
@Singleton
class SyncApplier @Inject constructor(
    private val dao: DeviceSyncDao,
    private val reader: SyncStateReader,
    private val podcastDao: PodcastDao,
    private val bookDao: BookDao,
    private val queue: EpisodeQueue,
    private val actions: SyncActions,
    private val clock: ClockOffset,
    private val statsDao: StatsDao,
    private val identity: DeviceIdentity,
    private val playing: PlayingBook = PlayingBook(),
    private val waits: FeedWaits = MemoryFeedWaits(),
    /** `null`: the music listening history doesn't sync (tests of other kinds). */
    private val musicPlays: MusicPlaysSync? = null,
) {
    /** [waits] as read once and changed since; under [waitsLock]. */
    private var waitState: FeedWaitState? = null
    private val waitsLock = Mutex()

    /**
     * Feed keys of subscriptions of other devices that ask for a login here; the user can subscribe them by hand with it, after which
     * they follow the other devices. Without a hint such a subscription never shows up (review6 X22). Kept between processes; only
     * those whose state still waits here: one given up on is no longer tried, and its hint stood for good (review6 9.13).
     */
    val feedsNeedingLogin: Flow<Set<String>> =
        combine(waits.loginNeeded, dao.observeWaitingKeys(SyncKind.FEED.name)) { marked, waiting -> marked intersect waiting.toSet() }

    /**
     * Adopts those of [remote] that win against the ledger and applies them. [applyDeletions] `false` during the first exchange of a
     * channel: then nothing is removed here. Plays of music don't win or lose, they add up ([addUpPlays]).
     */
    suspend fun adopt(remote: List<SyncRecord>, applyDeletions: Boolean, now: Long = System.currentTimeMillis()): AdoptResult {
        if (!applyDeletions) outlastTombstones(remote)
        val (plays, states) = remote.partition { it.kind == SyncKind.MUSIC_PLAYS }
        val winners = states
            .groupBy { it.id }
            .mapNotNull { (_, versions) -> versions.maxWithOrNull(compareBy<SyncRecord> { it.changedAt }.thenBy { it.origin }) }
            .filter { SyncMerge.wins(dao.record(it.kind.name, it.key), it, applyDeletions) } + addUpPlays(plays)
        if (winners.isEmpty()) return AdoptResult(0, 0, 0)
        dao.write(winners.map { it.toEntity(pending = true, pendingSince = now) })
        val applied = apply(winners.map { it.toEntity() }, now)
        Log.i(TAG, "Adopted ${winners.size} states, applied $applied")
        return AdoptResult(winners.size, applied, winners.size - applied)
    }

    /**
     * The months of music in [remote] that bring plays the ledger doesn't have, or a newer version of the same ones. The newest
     * version names the songs; if others hold plays it lacks (two devices wrote the month without knowing of each other), the result
     * is a new record with all of them, the same on every device.
     */
    private suspend fun addUpPlays(remote: List<SyncRecord>): List<SyncRecord> = remote.groupBy { it.id }.mapNotNull { (id, found) ->
        val local = dao.record(id.kind.name, id.key)?.toRecord()
        val versions = (found + listOfNotNull(local))
            .filter { !it.deleted }
            .mapNotNull { record -> MusicPlaysPayload.serializer().decodeOrNull(record.payload)?.let { record to it } }
            .sortedWith(
                compareByDescending<Pair<SyncRecord, MusicPlaysPayload>> { it.first.changedAt }
                    .thenByDescending { it.first.origin }
                    .thenByDescending { it.first.payload },
            )
        val newest = versions.firstOrNull()?.first ?: return@mapNotNull null
        // Normalized like the sum, so that only plays make a difference.
        val newestPlays = MusicPlays.payload(MusicPlays.plays(versions.first().second))
        val all = versions.drop(1).fold(newestPlays) { sum, (_, plays) -> MusicPlays.union(sum, plays) }
        val result = if (all == newestPlays) {
            newest
        } else {
            newest.copy(changedAt = newest.changedAt + 1, origin = identity.deviceId, payload = MusicPlaysPayload.serializer().encode(all))
        }
        result.takeIf { local == null || local.deleted || it.payload != local.payload }
    }

    /**
     * During the first exchange of a channel a tombstone of another device is passed over. Left alone, it would win as soon as the
     * other device writes its file again (the state here is older than the removal), and the first exchange would only have delayed
     * the removal. So what exists here and stands against a tombstone gets a time just after it and wins on every device for good
     * (`sync_konzept.md` D4: what exists on one device is kept). Only for subscriptions and books from ARD Sounds
     * ([SyncKind.outlastsRemovals]). What counts is the newest version: an older state on a third device that hasn't written its file
     * for long must not hide a removal that wins later (review6 XN8). The removal of the old address of a moved subscription is no
     * removal: outlasted, it would bring the old address back on the other devices if following the move fails here (XN9).
     */
    private suspend fun outlastTombstones(remote: List<SyncRecord>) {
        val movedAway = remote.asSequence()
            .filter { it.kind == SyncKind.FEED && !it.deleted }
            .flatMap { FeedPayload.serializer().decodeOrNull(it.payload)?.previousUrls.orEmpty() }
            .map(SyncKeys::feedKey)
            .toSet()
        val bumped = remote.groupBy { it.id }.mapNotNull { (id, versions) ->
            if (!id.kind.outlastsRemovals) return@mapNotNull null
            if (id.kind == SyncKind.FEED && (id.key in movedAway || waitsForMove(id.key))) return@mapNotNull null
            val newest = versions.maxWith(compareBy<SyncRecord> { it.changedAt }.thenBy { it.origin })
            if (!newest.deleted) return@mapNotNull null
            val tombstoneAt = newest.changedAt
            val local = dao.record(id.kind.name, id.key) ?: return@mapNotNull null
            if (local.deleted || local.pending || local.changedAt > tombstoneAt) return@mapNotNull null
            local.copy(changedAt = tombstoneAt + 1, origin = identity.deviceId)
        }
        if (bumped.isEmpty()) return
        dao.write(bumped)
        Log.i(TAG, "${bumped.size} states outlast removals of other devices")
    }

    /**
     * Tries again what waits for its place; e.g. after a subscription fetched its episodes. Plays of music never wait: those whose
     * song was missing are added here once the library changed ([MusicPlaysSync.repair]).
     */
    suspend fun retryPending(now: Long = System.currentTimeMillis()): Int {
        repairMusicPlays()
        val pending = dao.pendingRecords()
        if (pending.isEmpty()) return 0
        return apply(pending, now)
    }

    /** Applies [records] in an order where subscriptions come before their episodes and the queue last. @return how many applied. */
    private suspend fun apply(records: List<SyncRecordEntity>, now: Long): Int {
        var names = reader.names()
        var applied = 0
        var feedsChanged = false
        var newScopes = false
        // Episodes heard elsewhere ([EpisodeQueue.listenedElsewhere]); before the queue of another device, which may then win.
        val listened = mutableListOf<Long>()
        suspend fun queueListened() {
            if (listened.isEmpty()) return
            queue.listenedElsewhere(listened)
            listened.clear()
        }
        // Within a kind the states come before the tombstones: the new address of a moved subscription before the removal of the old.
        for (record in records.sortedWith(compareBy({ ORDER.indexOf(SyncKind.of(it.kind)) }, { it.deleted }))) {
            val kind = SyncKind.of(record.kind) ?: continue
            if (kind != SyncKind.FEED && feedsChanged) {
                names = reader.names()
                feedsChanged = false
            }
            if (kind == SyncKind.QUEUE) queueListened()
            val done = try {
                applyOne(kind, record, names, now, listened)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Not applied yet: ${record.kind} (${e.message})")
                false
            } catch (e: Exception) {
                Log.e(TAG, "Not applied: ${record.kind}", e)
                false
            }
            if (kind == SyncKind.FEED && done) feedsChanged = true
            if (done && !record.deleted && (kind == SyncKind.FEED || kind == SyncKind.ARD_BOOK)) newScopes = true
            if (done) {
                applied++
                // A state that waited was passed over by the channels that ran meanwhile (their episode lookup found nothing). A new
                // sequence number offers it to them again; the pending flag alone left it behind for good (review6 X17).
                if (record.pending) {
                    dao.write(listOf(record.copy(pending = false, pendingSince = null)))
                } else {
                    dao.setPending(record.kind, record.key, pending = false, pendingSince = null)
                }
            } else if (!record.pending) {
                dao.setPending(record.kind, record.key, pending = true, pendingSince = now)
            }
        }
        queueListened()
        // The queue may name episodes of a subscription that has only arrived now.
        if (newScopes && records.none { it.kind == SyncKind.QUEUE.name }) {
            dao.record(SyncKind.QUEUE.name, SyncKeys.QUEUE)?.let { applyQueue(it, reader.names()) }
        }
        return applied
    }

    /** `true` if the state is in place (or there is nothing to do), `false` if it has to wait. */
    private suspend fun applyOne(
        kind: SyncKind,
        record: SyncRecordEntity,
        names: LocalSyncState,
        now: Long,
        listened: MutableList<Long>,
    ): Boolean = when (kind) {
        SyncKind.FEED -> applyFeed(record, names, now)
        SyncKind.PROGRESS -> applyProgress(record, names, listened)
        SyncKind.BOOK_EFFECTS -> applyEffects(record, names)
        SyncKind.STAR -> applyStar(record, names)
        SyncKind.BOOKMARK -> applyBookmark(record, names)
        SyncKind.QUEUE -> applyQueue(record, names)
        SyncKind.ARD_BOOK -> applyArdBook(record)
        SyncKind.LISTENING -> applyListening(record, names)
        SyncKind.BOOK_LISTENING -> applyBookListening(record, names)
        SyncKind.MUSIC_PLAYS -> applyMusicPlays(record)
    }

    private suspend fun applyFeed(record: SyncRecordEntity, names: LocalSyncState, now: Long): Boolean {
        // Not by name alone: a subscription that moved just now (below) is still listed under its old address in [names].
        val existing = names.feedIds[record.key]?.takeIf { podcastDao.feed(it)?.url?.let(SyncKeys::feedKey) == record.key }
        if (existing != null || record.deleted) noLongerNeedsLogin(record.key)
        if (record.deleted) {
            if (existing == null) return true
            // The removal belongs to a move whose new address hasn't arrived here: keep the subscription until it does.
            if (waitsForMove(record.key)) return false
            actions.unsubscribe(existing)
            return true
        }
        val payload = FeedPayload.serializer().decodeOrNull(record.payload) ?: return true
        val movedFrom = if (existing == null) movedSubscription(payload, names, now) else null
        val feedId = existing ?: movedFrom?.let { moved -> if (followMove(record.key, moved, payload.url, now)) moved else return false }
            ?: subscribeNew(record.key, payload.url, now) ?: return false
        val before = podcastDao.feed(feedId) ?: return false
        // gpodder knows addresses only. A subscription that first arrives from there keeps what subscribing gave it ("Subscribe new
        // podcasts with automatic download" and the like) instead of the plain defaults of such a record (review6 X21). Decided by
        // the payload, not the origin: gpodder reporting a subscription whose settings from another device wait here carries them
        // (XN10).
        val addressOnly = existing == null && movedFrom == null && payload.addressOnly
        if (addressOnly) {
            if (before.archived != payload.archived) podcastDao.setArchived(feedId, payload.archived)
        } else {
            applySettings(feedId, payload, before)
        }
        when {
            payload.archived && !before.archived -> actions.archived(feedId)
            !payload.archived && before.archived -> actions.reactivated(feedId)
        }
        return true
    }

    private suspend fun applySettings(feedId: String, payload: FeedPayload, before: PodcastFeedEntity) {
        podcastDao.setSyncedSettings(
            feedId = feedId,
            archived = payload.archived,
            autoDownload = payload.autoDownload,
            autoDownloadCount = payload.autoDownloadCount,
            newestFirst = payload.newestFirst,
            continuous = payload.continuous,
            notifyNew = payload.notifyNew,
            keepUpdated = payload.keepUpdated,
            speed = payload.speed,
            skipSilence = payload.skipSilence,
            volumeBoostDb = payload.volumeBoostDb,
            skipIntroS = payload.skipIntroS,
            skipOutroS = payload.skipOutroS,
            episodeFilter = EpisodeFilter.entries.firstOrNull { it.name == payload.episodeFilter } ?: before.episodeFilter,
            listOldestFirst = payload.listOldestFirst,
            queueMode = FeedQueueMode.entries.firstOrNull { it.name == payload.queueMode } ?: before.queueMode,
            keepEpisodes = payload.keepEpisodes,
        )
        // The episodes name the subscription by its title, so only a changed one is written.
        if (payload.customTitle != before.customTitle) podcastDao.setCustomTitle(feedId, payload.customTitle, asGiven = true)
        // A record of an older version knows neither tags nor the time from which episodes count as new: the ones here stay.
        payload.tags?.let(FeedTags::encode)?.takeIf { it != before.tags }?.let { podcastDao.setTags(feedId, it) }
        payload.newFrom?.takeIf { it != before.newFrom }?.let { podcastDao.setNewFrom(feedId, it) }
    }

    /**
     * Subscribes to a feed that is new here. A failure is not tried again at once: every run (30 s after each pause) would ask a
     * feed that is not there or protected again, twice (https, http). One that wants a login waits a day; the user may subscribe it by
     * hand before.
     */
    private suspend fun subscribeNew(key: String, url: String, now: Long): String? {
        if (waiting(key, now)) return null
        val feedId = try {
            actions.subscribe(url)
        } catch (_: FeedLoginRequiredException) {
            updateWaits(now) { it.copy(retryAt = it.retryAt + (key to now + LOGIN_RETRY_MS), loginNeeded = it.loginNeeded + key) }
            return null
        }
        if (feedId == null) {
            updateWaits(now) { it.copy(retryAt = it.retryAt + (key to now + UNREACHABLE_RETRY_MS)) }
            return null
        }
        updateWaits(now) { it.copy(retryAt = it.retryAt - key, loginNeeded = it.loginNeeded - key) }
        return feedId
    }

    /** Whether a failed subscription or move of [key] waits before it is tried again ([FeedWaits], review6 9.3, X22). */
    private suspend fun waiting(key: String, now: Long): Boolean = waitsLock.withLock {
        val state = waitState ?: waits.read().also { waitState = it }
        (state.retryAt[key] ?: 0L) > now
    }

    /** Changes the waits and keeps them, without those that are over; written only when something changed. */
    private suspend fun updateWaits(now: Long = System.currentTimeMillis(), change: (FeedWaitState) -> FeedWaitState) = waitsLock.withLock {
        val current = waitState ?: waits.read()
        val changed = change(current)
        val next = changed.copy(retryAt = changed.retryAt.filterValues { it > now })
        waitState = next
        if (next != current) waits.write(next)
    }

    /**
     * Follows a move of another device. A failure waits like a new subscription ([subscribeNew]): every run would load the new feed
     * again otherwise, for as long as the state waits (review6 XN9).
     */
    private suspend fun followMove(key: String, feedId: String, url: String, now: Long): Boolean {
        if (waiting(key, now)) return false
        if (!actions.follow(feedId, url)) {
            updateWaits(now) { it.copy(retryAt = it.retryAt + (key to now + UNREACHABLE_RETRY_MS)) }
            return false
        }
        updateWaits(now) { it.copy(retryAt = it.retryAt - key) }
        return true
    }

    private suspend fun noLongerNeedsLogin(key: String) {
        updateWaits { it.copy(loginNeeded = it.loginNeeded - key) }
    }

    /**
     * The subscription here that is at one of the previous addresses of [payload]: it moved on another device. Not long after the
     * move ([FeedMoves.TTL_MS]): an old address may be a different podcast by then.
     */
    private fun movedSubscription(payload: FeedPayload, names: LocalSyncState, now: Long): String? {
        if (payload.movedAt?.let { now - it >= FeedMoves.TTL_MS } == true) return null
        return payload.previousUrls.firstNotNullOfOrNull { names.feedIds[SyncKeys.feedKey(it)] }
    }

    /** Whether a state of the ledger still waiting to be applied moves the subscription [key] to a new address. */
    private suspend fun waitsForMove(key: String): Boolean = dao.pendingRecords().any { pending ->
        pending.kind == SyncKind.FEED.name && !pending.deleted &&
            FeedPayload.serializer().decodeOrNull(pending.payload)?.previousUrls.orEmpty().any { SyncKeys.feedKey(it) == key }
    }

    /** The `bookId` of an item key; `null` while its scope or book doesn't exist here. */
    private suspend fun bookOf(item: String, names: LocalSyncState): Long? {
        val (scope, remoteId) = SyncKeys.splitItem(item) ?: return null
        val serverId = names.serverIdOf(scope) ?: return null
        return bookDao.bookByRemote(serverId, remoteId)?.bookId
    }

    /** Adds the book to [listened] if the state moves its position somewhere not at the start (heard elsewhere). */
    private suspend fun applyProgress(record: SyncRecordEntity, names: LocalSyncState, listened: MutableList<Long>): Boolean {
        // Progress never leaves tombstones (SyncKind.removedWhenAbsent); one from a newer version is ignored.
        if (record.deleted) return true
        val payload = ProgressPayload.serializer().decodeOrNull(record.payload) ?: return true
        val bookId = bookOf(record.key, names) ?: return false
        // A state of this device newer than the one that came stays; the next refresh records it and sends it out. Usually the ledger
        // has decided already, but not after a feed move: the episodes have new keys there, and the other device's states would win
        // without comparison over what was heard here since (review6 XN9).
        val local = bookDao.progress(bookId)
        if (local != null && local.updatedAt > clock.toDevice(record.changedAt)) return true
        // The running episode keeps this device's position; the foreign one waits until it no longer plays (concept 2.5, review6 X27).
        // Speed and effects are no position: they apply now, otherwise the next save here would carry the old ones back (XN3).
        if (playing.isPlaying(bookId)) {
            setEffectsIfChanged(bookId, payload.speed, payload.skipSilence, payload.volumeBoostDb)
            return false
        }
        bookDao.upsertProgress(
            BookProgressEntity(
                bookId = bookId,
                positionMs = payload.positionMs,
                durationMs = payload.durationMs,
                finished = payload.finished,
                speed = payload.speed,
                updatedAt = clock.toDevice(record.changedAt),
                hidden = payload.hidden,
                skipSilence = payload.skipSilence,
                volumeBoostDb = payload.volumeBoostDb,
                finishedAt = payload.finishedAt,
            ),
        )
        if (!payload.finished && payload.positionMs > 0 && payload.positionMs != local?.positionMs) listened += bookId
        return true
    }

    private suspend fun applyEffects(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        if (record.deleted) return true
        val payload = EffectsPayload.serializer().decodeOrNull(record.payload) ?: return true
        val bookId = bookOf(record.key, names) ?: return false
        // Applied while the book plays too: effects are no position (review6 XN3); held back, the next save here sent the old ones.
        if (bookDao.progress(bookId) != null) {
            // Only the effects: a row read and written back would undo the position saved in between (every 15 s while playing).
            bookDao.setEffects(bookId, payload.speed, payload.skipSilence, payload.volumeBoostDb)
        } else {
            // Audiobookshelf keeps the position: a new row starts at 0 and older than any state of the server.
            bookDao.upsertProgress(
                BookProgressEntity(
                    bookId = bookId, positionMs = 0, durationMs = 0, updatedAt = 0,
                    speed = payload.speed, skipSilence = payload.skipSilence, volumeBoostDb = payload.volumeBoostDb,
                ),
            )
        }
        return true
    }

    /**
     * Speed and effects of an existing row, written only if they differ: a waiting state is retried every run, and a write without
     * a change would still mark the table as changed.
     */
    private suspend fun setEffectsIfChanged(bookId: Long, speed: Float?, skipSilence: Boolean?, volumeBoostDb: Int?) {
        val row = bookDao.progress(bookId) ?: return
        if (row.speed == speed && row.skipSilence == skipSilence && row.volumeBoostDb == volumeBoostDb) return
        bookDao.setEffects(bookId, speed, skipSilence, volumeBoostDb)
    }

    private suspend fun applyStar(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        val bookId = bookOf(record.key, names)
        if (record.deleted) {
            bookId?.let { podcastDao.setStarred(listOf(it), null) }
            return true
        }
        val payload = StarPayload.serializer().decodeOrNull(record.payload) ?: return true
        podcastDao.setStarredAt(bookId ?: return false, payload.starredAt)
        return true
    }

    private suspend fun applyBookmark(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        val (scope, remoteId, positionMs) = SyncKeys.splitBookmark(record.key) ?: return true
        val bookId = bookOf(SyncKeys.item(scope, remoteId), names)
        val existing = bookId?.let { id -> bookDao.bookmarksOf(listOf(id)).filter { !it.deleted && it.positionMs == positionMs } }.orEmpty()
        if (record.deleted) {
            existing.forEach { bookDao.deleteBookmark(it.bookmarkId) }
            return true
        }
        val payload = BookmarkPayload.serializer().decodeOrNull(record.payload) ?: return true
        if (bookId == null) return false
        val updatedAt = clock.toDevice(record.changedAt)
        val first = existing.firstOrNull()
        if (first == null) {
            bookDao.insertBookmark(
                BookmarkEntity(bookId = bookId, positionMs = positionMs, title = payload.title, note = payload.note, createdAt = payload.createdAt, updatedAt = updatedAt),
            )
        } else {
            bookDao.updateBookmark(first.copy(title = payload.title, note = payload.note, createdAt = payload.createdAt, updatedAt = updatedAt))
            existing.drop(1).forEach { bookDao.deleteBookmark(it.bookmarkId) }
        }
        return true
    }

    /**
     * The lists as the record has them, as far as their subscriptions and servers exist here; entries of this device that never sync
     * (podcasts and books from the device, trials) keep their place behind. Entries missing here stay in the record (see
     * [SyncLedger]); once their subscription arrives, the record is applied again ([adopt] applies the queue after the subscriptions).
     *
     * Episodes that joined the queue here on their own and are missing from the record keep their place at the end, unless the
     * other device removed them by hand: that device took the list over before they arrived here, or is a version that left new
     * episodes out of the list (review7 O6, O7). Arrivals reach every device by themselves, only the user's order travels.
     */
    private suspend fun applyQueue(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        if (record.deleted) return true
        val payload = QueuePayload.serializer().decodeOrNull(record.payload) ?: return true
        val current = queue.storedLists()
        fun List<String>.translated() = mapNotNull(names::bookKeyOfItem)
        fun List<String>.deviceOnly() = filter { names.itemOfBookKey(it) == null && it.contains(BookKeys.SEPARATOR) }
        fun merge(remote: List<String>, local: List<String>) = (remote.translated() + local.deviceOnly()).distinct()
        val hidden = merge(payload.hidden, current.hidden)
        val remoteOrder = merge(payload.order, current.order)
        val ownArrived = current.arrived.orEmpty()
        val ownArrivals = ownArrived.filter { it in current.order && it !in remoteOrder && it !in hidden }
        // What the other device says arrived on its own, and of this device's arrivals those it can't know or didn't have yet. A
        // version that doesn't say (null) leaves this device's notes as they are.
        val arrived = payload.arrived?.let { remote ->
            remote.translated() + ownArrived.filter { it in ownArrivals || names.itemOfBookKey(it) == null }
        }
        queue.replaceStoredLists(
            QueueLists(
                order = remoteOrder + ownArrivals,
                hidden = hidden,
                recentHidden = merge(payload.recentHidden, current.recentHidden),
                recentCleared = merge(payload.recentCleared, current.recentCleared),
                arrived = arrived,
            ),
        )
        return true
    }

    private suspend fun applyArdBook(record: SyncRecordEntity): Boolean {
        val existing = bookDao.bookByRemote(ARD_BOOK_SERVER_ID, record.key)
        if (record.deleted) {
            existing?.let { actions.removeArdBook(it.bookId) }
            return true
        }
        if (existing != null) return true
        val payload = ArdBookPayload.serializer().decodeOrNull(record.payload) ?: return true
        return actions.addArdBook(record.key, payload.addedAt) != null
    }

    /**
     * The listening time of a device in a podcast replaces what this device holds of it: that device's share, or this device's own
     * (counted and imported) if a reset or a feed move elsewhere changed it. It goes into the group of the subscription here, otherwise
     * into one that already has numbers of the podcast, so the statistics show it as one podcast. Never waits: the statistics don't
     * need the subscription.
     */
    private suspend fun applyListening(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        val (deviceId, feedKey) = SyncKeys.splitListening(record.key) ?: return true
        val own = deviceId == identity.deviceId
        val source = if (own) ListeningStatEntity.SOURCE_APP else ListeningStatEntity.deviceSource(deviceId)
        val sources = if (own) listOf(ListeningStatEntity.SOURCE_APP, ListeningStatEntity.SOURCE_IMPORTED) else listOf(source)
        fun List<String>.ofPodcast() = filter { !it.startsWith(LOCAL_PODCAST_PREFIX) && SyncKeys.feedKey(it) == feedKey }
        val replaced = statsDao.groupKeysOf(BookKind.EPISODE, sources).ofPodcast()
        if (record.deleted) {
            statsDao.replaceShare(BookKind.EPISODE, sources, replaced, emptyList(), emptyList())
            return true
        }
        val payload = ListeningPayload.serializer().decodeOrNull(record.payload) ?: return true
        val groupKey = names.feedIds[feedKey]?.let { podcastDao.feed(it)?.url }
            ?: statsDao.groupKeysOf(BookKind.EPISODE).ofPodcast().minOrNull()
            ?: SyncKeys.urlOf(feedKey)
        val (stats, days) = listeningRows(payload, groupKey, source)
        statsDao.replaceShare(BookKind.EPISODE, sources, replaced, stats, days)
        return true
    }

    /**
     * The listening time of a device in the books of one source ([SyncKeys.bookStatsScope]) replaces what this device holds of it,
     * as [applyListening] for a podcast. A WebDAV share not set up here keeps its address as the group; the books are linked once it
     * is (their next change). Never waits.
     */
    private suspend fun applyBookListening(record: SyncRecordEntity, names: LocalSyncState): Boolean {
        val (deviceId, scope) = SyncKeys.splitListening(record.key) ?: return true
        val groupKey = SyncKeys.bookStatsGroup(scope, names) ?: return true
        val own = deviceId == identity.deviceId
        val source = if (own) ListeningStatEntity.SOURCE_APP else ListeningStatEntity.deviceSource(deviceId)
        val sources = if (own) listOf(ListeningStatEntity.SOURCE_APP, ListeningStatEntity.SOURCE_IMPORTED) else listOf(source)
        val replaced = statsDao.groupKeysOf(BookKind.BOOK, sources).filter { SyncKeys.bookStatsScope(it, names) == scope }
        if (record.deleted) {
            statsDao.replaceShare(BookKind.BOOK, sources, replaced, emptyList(), emptyList())
            return true
        }
        val payload = ListeningPayload.serializer().decodeOrNull(record.payload) ?: return true
        val (stats, days) = listeningRows(payload, groupKey, source, BookKind.BOOK)
        statsDao.replaceShare(BookKind.BOOK, sources, replaced, stats, days)
        return true
    }

    /**
     * Adds the plays of a device in a month that are not here (`sync_konzept.md` 11). Never waits: plays whose song is missing are
     * added by [repairMusicPlays] once it is here.
     */
    private suspend fun applyMusicPlays(record: SyncRecordEntity): Boolean {
        val sync = musicPlays ?: return true
        if (record.deleted) return true
        val (deviceId, month) = SyncKeys.splitListening(record.key) ?: return true
        val payload = MusicPlaysPayload.serializer().decodeOrNull(record.payload) ?: return true
        sync.apply(deviceId, month, payload, identity.deviceId)
        return true
    }

    private suspend fun repairMusicPlays() {
        val sync = musicPlays ?: return
        try {
            sync.repair(dao.recordsOf(SyncKind.MUSIC_PLAYS.name), identity.deviceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Plays of other devices not added", e)
        }
    }

    internal companion object {
        private const val TAG = "SyncApplier"
        internal const val UNREACHABLE_RETRY_MS = 30L * 60_000
        internal const val LOGIN_RETRY_MS = 24L * 60 * 60_000

        /** Subscriptions and books first: the others need them. The queue last: it needs the subscriptions only to translate. */
        private val ORDER = listOf(
            SyncKind.FEED, SyncKind.ARD_BOOK, SyncKind.PROGRESS, SyncKind.BOOK_EFFECTS, SyncKind.STAR, SyncKind.BOOKMARK, SyncKind.LISTENING,
            SyncKind.BOOK_LISTENING, SyncKind.MUSIC_PLAYS, SyncKind.QUEUE,
        )
    }
}
