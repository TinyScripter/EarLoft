package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ledger of synced states (`sync_konzept.md` 2.2). [refresh] compares this device's state with `sync_records` and
 * writes what changed, instead of every write path reporting its change: that way none can be forgotten (as with `user.db`,
 * review K9).
 *
 * - New or changed → the state with its row's time (or now), corrected by the [ClockOffset], and at least just after the
 *   previous record: a local change after adopting a newer state is newer, even if this device's clock is behind.
 * - The first time (empty ledger), states without a time of their own (subscription settings, the queue) are of
 *   [UNKNOWN_AGE]: they were not just changed, so what other devices already synced wins over them. Otherwise a device joining
 *   with defaults (an empty queue) would overwrite the others.
 * - Gone → a tombstone, for kinds where absence means removal ([SyncKind.removedWhenAbsent]). Not for bookmarks of a WebDAV share
 *   gone here, nor of a scope another share at the same address just took over ([DavScopeHolders]): those wait to be applied to it.
 * - Records adopted but not applied yet ([SyncRecordEntity.pending]) are left alone, otherwise the device would answer them with
 *   its old state; unless the state here has a time of its own that is newer (the user listened meanwhile): that replaces them.
 * - The queue only compares what this device can know; entries of subscriptions and servers missing here stay in the record. Its
 *   time is that of the user's last change (`SyncStateReader`), so a change made by the device itself (new episodes) is recorded
 *   just after the previous record and loses against an order arranged meanwhile on another device (review7 O6).
 * - Plays of music only ever add up ([musicPlaysPayload]): a play missing here (its song is gone or never was here) stays in the
 *   record.
 *
 * Everything that writes the ledger runs under [lock], the appliers too.
 */
@Singleton
class SyncLedger @Inject constructor(
    private val dao: DeviceSyncDao,
    private val reader: SyncStateReader,
    private val identity: DeviceIdentity,
    private val clock: ClockOffset,
    private val holders: DavScopeHolders = MemoryDavScopeHolders(),
) {
    val lock = Mutex()

    /** Under [lock]: records this device's changes; returns how many records were written. */
    suspend fun refresh(): Int = lock.withLock { refreshLocked() }

    /** For callers that already hold [lock]. */
    suspend fun refreshLocked(now: Long = System.currentTimeMillis()): Int = refreshLocked(reader.read(), now)

    internal suspend fun refreshLocked(state: LocalSyncState, now: Long): Int {
        val records = dao.records().mapNotNull { record -> record.id?.let { it to record } }.toMap()
        val untimed = if (records.isEmpty()) UNKNOWN_AGE else clock.correct(now)
        val origin = identity.deviceId
        val writes = ArrayList<SyncRecordEntity>()
        val revived = ArrayList<SyncRecordEntity>()

        for ((id, item) in state.items) {
            val previous = records[id]
            if (previous != null && revivesGivenUp(id.kind, item, previous)) {
                revived += previous
                continue
            }
            // Left alone, a waiting state is not answered with this device's old state. A state of its own that is newer than the
            // waiting one replaces it, though: applying the waiting one later would overwrite what was done here meanwhile.
            if (previous?.pending == true && !isNewerThan(item, previous) && !replacesGivenUp(item, previous)) continue
            val payload = when (id.kind) {
                SyncKind.QUEUE -> queuePayload(item.payload, previous, state)
                SyncKind.FEED -> feedPayload(item.payload, previous, now)
                SyncKind.MUSIC_PLAYS -> musicPlaysPayload(item.payload, previous, id.key)
                else -> item.payload
            }
            if (previous != null && !previous.deleted && samePayload(id.kind, previous.payload, payload, state)) continue
            val changedAt = maxOf(item.changedAt?.let(clock::correct) ?: untimed, (previous?.changedAt ?: Long.MIN_VALUE) + 1)
            writes += SyncRecordEntity(id.kind.name, id.key, changedAt, deleted = false, origin = origin, payload = payload, seq = 0)
        }

        val corrected = clock.correct(now)
        val heldBefore = holders.read()
        val handedOver = handedOverScopes(heldBefore, state)
        val waiting = ArrayList<SyncRecordEntity>()
        for ((id, previous) in records) {
            if (previous.deleted || previous.pending || id in state.items || !id.kind.removedWhenAbsent) continue
            if (ofShareGoneHere(id, state)) continue
            if (ofScopeHandedOver(id, handedOver)) {
                waiting += previous
                continue
            }
            val changedAt = maxOf(corrected, previous.changedAt + 1)
            // The last state stays along: a channel may need it to name what was removed (a gpodder server needs the address).
            writes += SyncRecordEntity(id.kind.name, id.key, changedAt, deleted = true, origin = origin, payload = previous.payload, seq = 0)
        }

        dao.write(writes)
        (revived + waiting).forEach { dao.setPending(it.kind, it.key, pending = true, pendingSince = now) }
        // Only now: if the refresh broke off before, the next one still sees the handover.
        if (heldBefore != state.shareIds) holders.write(state.shareIds)
        if (writes.isNotEmpty()) Log.d(TAG, "${writes.size} changes recorded")
        if (revived.isNotEmpty()) Log.i(TAG, "${revived.size} states given up on are tried again")
        if (waiting.isNotEmpty()) Log.i(TAG, "${waiting.size} bookmarks wait for the share that took over their scope")
        return writes.size
    }

    /**
     * WebDAV scopes held by another share than at the last refresh: a share at the same address was added or removed and the scope
     * moved ([SyncStateReader]), or the address is held here again after a while without. The same folder, so the same books; the
     * bookmarks recorded for the scope are applied to the new share ([SyncApplier.retryPending]) instead of being removed on every
     * device. Nothing before the first refresh that knew the holders: no handover can be told from a bookmark deleted meanwhile.
     */
    private fun handedOverScopes(heldBefore: Map<String, String>?, state: LocalSyncState): Set<String> {
        if (heldBefore == null) return emptySet()
        return state.shareIds.filter { (scope, serverId) -> heldBefore[scope] != serverId }.keys
    }

    private fun ofScopeHandedOver(id: SyncId, handedOver: Set<String>): Boolean {
        if (id.kind != SyncKind.BOOKMARK || handedOver.isEmpty()) return false
        return SyncKeys.splitBookmark(id.key)?.first in handedOver
    }

    /**
     * For callers that hold [lock], when [channelId] is connected for the first time and publishes the whole ledger
     * ([SyncChannel.carriesWholeLedger]): this device's own tombstones stay out of it (as far as every other channel has sent them
     * already). What was removed while the channel was off is not a removal the other devices should follow; they bring those
     * subscriptions back instead (`sync_konzept.md` D4). The tombstones leave the ledger, so every whole-ledger channel loses them.
     */
    suspend fun dropOwnTombstonesLocked(channelId: String) {
        val dropped = dao.deleteOwnTombstonesSentElsewhere(identity.deviceId, channelId)
        if (dropped > 0) Log.i(TAG, "$dropped own tombstones stay out of the first exchange with $channelId")
    }

    /**
     * Whether [id] is a bookmark in a WebDAV share that doesn't exist here (any more, or at this address): shares don't sync,
     * each device has its own. Removing one here, or changing its address, is no decision about the bookmarks on the other
     * devices that still have it; they stay there.
     */
    private fun ofShareGoneHere(id: SyncId, state: LocalSyncState): Boolean {
        if (id.kind != SyncKind.BOOKMARK) return false
        val scope = SyncKeys.splitBookmark(id.key)?.first ?: return false
        return SyncKeys.isDav(scope) && !state.isKnown(scope)
    }

    /** Whether [item] has a time of its own, after [waiting] was recorded. */
    private fun isNewerThan(item: LocalItem, waiting: SyncRecordEntity): Boolean =
        ownTime(item, waiting)?.let { clock.correct(it) > waiting.changedAt } == true

    /**
     * The time [item] was changed, if it has one of its own. The effects of an Audiobookshelf book carry the time of its position
     * (the server's, after a pull): a newer position says nothing about the effects, and replacing a waiting state of another device
     * with them would send the old speed back to it (review6 XN3).
     */
    private fun ownTime(item: LocalItem, waiting: SyncRecordEntity): Long? =
        item.changedAt.takeUnless { waiting.kind == SyncKind.BOOK_EFFECTS.name }

    /**
     * Whether [item], a state without a time of its own (a subscription), takes the place of a state that was given up
     * on ([SyncRecordEntity.givenUp]): it exists here after all, so the user made it by hand. Without a time it could never be newer,
     * and the subscription would never sync again, its settings nor its removal (review6 XN2). A state with a time keeps the
     * comparison by time: an older one must not overwrite what another device recorded later.
     */
    private fun replacesGivenUp(item: LocalItem, waiting: SyncRecordEntity): Boolean = waiting.givenUp && ownTime(item, waiting) == null

    /**
     * Whether the effects of another device, given up on while their book was missing here, are tried again instead: the book is
     * here now and has no effects of its own ([item] has the defaults). Replaced by them ([replacesGivenUp]), they went out as the
     * newer state and turned the other device's speed back (review6 9.13). Effects set here by hand still replace them.
     */
    private fun revivesGivenUp(kind: SyncKind, item: LocalItem, waiting: SyncRecordEntity): Boolean =
        kind == SyncKind.BOOK_EFFECTS && waiting.givenUp &&
            EffectsPayload.serializer().decodeOrNull(item.payload) == EffectsPayload()

    /** The queue of this device, keeping the entries of [previous] whose subscription or server doesn't exist here. */
    private fun queuePayload(mine: String, previous: SyncRecordEntity?, state: LocalSyncState): String {
        if (previous == null || previous.deleted) return mine
        val local = QueuePayload.serializer().decodeOrNull(mine) ?: return mine
        val before = QueuePayload.serializer().decodeOrNull(previous.payload) ?: return mine
        return QueuePayload.serializer().encode(local.keepingUnknown(before, state::isKnown))
    }

    /**
     * A subscription keeps the previous addresses of its record if this device doesn't know any (it didn't move it itself), as long
     * as devices may still hold an old address ([FeedMoves.TTL_MS] after the move). A record of an older version has no time of the
     * move; the time of the record stands in for it, kept from then on so that later changes of the settings don't extend it
     * (review6 XN9).
     */
    private fun feedPayload(mine: String, previous: SyncRecordEntity?, now: Long): String {
        if (previous == null || previous.deleted) return mine
        val local = FeedPayload.serializer().decodeOrNull(mine) ?: return mine
        if (local.previousUrls.isNotEmpty()) return mine
        val before = FeedPayload.serializer().decodeOrNull(previous.payload) ?: return mine
        if (before.previousUrls.isEmpty()) return mine
        val movedAt = before.movedAt ?: previous.changedAt
        if (now - movedAt >= FeedMoves.TTL_MS) return mine
        return FeedPayload.serializer().encode(local.copy(previousUrls = before.previousUrls, movedAt = movedAt))
    }

    /**
     * The plays here added to those of [previous] (`sync_konzept.md` 11): a record never loses a play, also not one whose song is
     * missing here. A play in both keeps the song of the record, except in this device's own: only the device that played it names its
     * song anew (tags changed). Otherwise two devices whose libraries name a song differently would rewrite each other's record for ever.
     */
    private fun musicPlaysPayload(mine: String, previous: SyncRecordEntity?, key: String): String {
        if (previous == null || previous.deleted) return mine
        val local = MusicPlaysPayload.serializer().decodeOrNull(mine) ?: return mine
        val before = MusicPlaysPayload.serializer().decodeOrNull(previous.payload) ?: return mine
        val own = SyncKeys.splitListening(key)?.first == identity.deviceId
        return MusicPlaysPayload.serializer().encode(if (own) MusicPlays.union(local, before) else MusicPlays.union(before, local))
    }

    /**
     * Whether this device's state is the one recorded. Compared as what they say, not as text: a text differing in a field only a
     * newer or older version knows, or in the scheme of a subscription's address (the key has none), is no change; otherwise
     * devices would answer each other with new records for ever and overwrite settings changed meanwhile.
     */
    private fun samePayload(kind: SyncKind, recorded: String?, mine: String, state: LocalSyncState): Boolean {
        if (recorded == mine) return true
        if (kind == SyncKind.QUEUE) {
            // Only what this device can know: the entries of known subscriptions and servers, in their order. A record of a version
            // that doesn't name arrived entries says none.
            fun comparable(text: String?) = QueuePayload.serializer().decodeOrNull(text)?.filter(state::isKnown)?.let { it.copy(arrived = it.arrived.orEmpty()) }
            val a = comparable(recorded) ?: return false
            val b = comparable(mine) ?: return false
            return a == b
        }
        val a = comparable(kind, recorded) ?: return false
        return a == comparable(kind, mine)
    }

    private fun comparable(kind: SyncKind, text: String?): Any? = when (kind) {
        // The address and its previous ones aren't state: the key stands for the address, the move is not decided by the ledger.
        // A record of an older version names no tags: the same as none, but tags kept here go out again for the newer devices. The same
        // goes for the time from which episodes count as new.
        SyncKind.FEED -> FeedPayload.serializer().decodeOrNull(text)
            ?.copy(url = "", previousUrls = emptyList(), movedAt = null, addressOnly = false)
            ?.let { it.copy(tags = it.tags.orEmpty(), newFrom = it.newFrom ?: 0) }
        SyncKind.PROGRESS -> ProgressPayload.serializer().decodeOrNull(text)
        SyncKind.BOOK_EFFECTS -> EffectsPayload.serializer().decodeOrNull(text)
        SyncKind.STAR -> StarPayload.serializer().decodeOrNull(text)
        SyncKind.BOOKMARK -> BookmarkPayload.serializer().decodeOrNull(text)
        SyncKind.QUEUE -> QueuePayload.serializer().decodeOrNull(text)
        SyncKind.ARD_BOOK -> ArdBookPayload.serializer().decodeOrNull(text)
        SyncKind.LISTENING, SyncKind.BOOK_LISTENING -> ListeningPayload.serializer().decodeOrNull(text)
        SyncKind.MUSIC_PLAYS -> MusicPlaysPayload.serializer().decodeOrNull(text)
    }

    /**
     * Forgets old tombstones and stops retrying states that never found their place. Those stay as known: dropped, they would come
     * back with the next change of another device's file, wait another 60 days and cost a query each run (review6 X23).
     */
    suspend fun prune(now: Long = System.currentTimeMillis()) = lock.withLock {
        val tombstones = dao.deleteTombstonesBefore(clock.correct(now) - SyncMerge.TOMBSTONE_TTL_MS)
        val pending = dao.giveUpPendingBefore(now - SyncMerge.PENDING_TTL_MS)
        if (tombstones + pending > 0) Log.i(TAG, "Pruned $tombstones tombstones, gave up on $pending pending states")
    }

    companion object {
        /** The time of a state that existed before the first sync and has no time of its own: older than any change. */
        const val UNKNOWN_AGE = 0L
        private const val TAG = "SyncLedger"
    }
}
