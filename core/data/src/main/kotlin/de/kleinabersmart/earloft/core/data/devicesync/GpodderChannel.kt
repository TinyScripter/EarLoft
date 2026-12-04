package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.dao.PodcastDao
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.model.isFinishedAt
import de.kleinabersmart.earloft.core.network.gpodder.GpEpisodeAction
import de.kleinabersmart.earloft.core.network.gpodder.GpodderApi
import de.kleinabersmart.earloft.core.network.gpodder.GpodderServer
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** The resume state of [GpodderChannel] (`sync_cursors.state`). */
@Serializable
internal data class GpodderState(
    /** `since` for the subscriptions of this device: the server's opaque value. */
    val subscriptionsSince: Long = 0,
    /** `since` for the episode actions, seconds. */
    val actionsSince: Long = 0,
    /** Last time all actions were fetched (ms); see [GpodderChannel.FULL_PULL_MS]. */
    val lastFullPullAt: Long = 0,
    /** Addresses the server cleaned up: its key → the key here ([SyncKeys.feedKey]). */
    val aliases: Map<String, String> = emptyMap(),
    /** Actions for subscriptions here (or arriving) whose episode isn't known yet; retried. */
    val unmatched: List<GpEpisodeAction> = emptyList(),
    /**
     * The subscriptions here at the last fetch ([SyncKeys.feedKey]). A new one (subscribed here, taken over, arrived from the server)
     * makes the next fetch a full one: the actions of other apps for it may be months old.
     */
    val knownFeeds: Set<String> = emptySet(),
)

/**
 * The gpodder channel (`sync_konzept.md` 5): standard gpodder API v2 or Nextcloud "GPodder Sync", nothing on top. It carries
 * subscriptions (archived = removed there, D2; removed there = archived here, D3) and episode progress as `play` and `new`
 * actions. Everything else stays with the other channels.
 */
@Singleton
class GpodderChannel @Inject constructor(
    private val api: GpodderApi,
    private val settings: DeviceSyncSettings,
    private val reader: SyncStateReader,
    private val dao: DeviceSyncDao,
    private val podcastDao: PodcastDao,
    private val clock: ClockOffset,
) : SyncChannel {

    override val id: String = ID

    override suspend fun isConnected(): Boolean = settings.currentGpodder() != null

    /** The same account connected again: what came from its server is there already (review6 9.3, X18). */
    override suspend fun broughtOwnOrigin(): Boolean {
        val key = settings.currentGpodder()?.key ?: return false
        return key == settings.gpodderOrigin()
    }

    /** The server of the connected account. @throws IOException if none is connected or its password is gone. */
    internal suspend fun server(): Pair<GpodderServer, GpodderAccount> {
        val account = settings.currentGpodder() ?: throw IOException("No gpodder account")
        val password = settings.gpodderPassword() ?: throw IOException("gpodder password missing")
        val url = account.baseUrl.toHttpUrlOrNull() ?: throw IOException("Invalid gpodder address")
        return GpodderServer(account.dialect, url, account.username, password, onServerTime = clock::sample) to account
    }

    override suspend fun push(records: List<SyncRecordEntity>, state: String, firstSync: Boolean): String {
        val (server, account) = server()
        var current = decodeState(state)
        val names = reader.names()

        val add = ArrayList<String>()
        val remove = ArrayList<String>()
        for (record in records.filter { it.kind == SyncKind.FEED.name }) {
            val payload = FeedPayload.serializer().decodeOrNull(record.payload) ?: continue
            if (!payload.url.isWebAddress()) continue
            when {
                !record.deleted && !payload.archived -> add += payload.url
                // The first exchange only adds (D4): an empty device must not empty the account.
                !firstSync -> remove += payload.url
            }
        }
        if (add.isNotEmpty() || remove.isNotEmpty()) {
            val result = api.uploadSubscriptionChanges(server, account.deviceId, add.distinct(), (remove - add.toSet()).distinct())
            val aliases = result.updateUrls.mapNotNull { pair ->
                val old = pair.getOrNull(0) ?: return@mapNotNull null
                val new = pair.getOrNull(1)?.takeIf { it.isNotBlank() && it != old } ?: return@mapNotNull null
                SyncKeys.feedKey(new) to SyncKeys.feedKey(old)
            }
            current = current.copy(aliases = current.aliases + aliases)
        }

        val actions = ArrayList<GpEpisodeAction>()
        val matchers = HashMap<String, EpisodeMatcher>()
        for (record in records.filter { it.kind == SyncKind.PROGRESS.name && !it.deleted }) {
            val payload = ProgressPayload.serializer().decodeOrNull(record.payload) ?: continue
            val untouched = payload.positionMs == 0L && !payload.finished
            if (firstSync && untouched) continue
            val (scope, remoteId) = SyncKeys.splitItem(record.key) ?: continue
            val feedId = SyncKeys.feedKeyOf(scope)?.let(names.feedIds::get) ?: continue
            val feedUrl = podcastDao.feed(feedId)?.url?.takeIf { it.isWebAddress() } ?: continue
            val audio = matchers.getOrPut(feedId) { EpisodeMatcher(podcastDao.episodeAudio(feedId)) }.audioOf(remoteId) ?: continue
            val guid = remoteId.takeIf { it != audio }
            val time = GpEpisodeAction.formatTime(record.changedAt)
            actions += if (untouched) {
                GpEpisodeAction(feedUrl, audio, GpEpisodeAction.NEW, guid = guid, timestamp = time, device = account.deviceId)
            } else {
                val total = (payload.durationMs / 1000).toInt().takeIf { it > 0 }
                val position = ((if (payload.finished && payload.durationMs > 0) payload.durationMs else payload.positionMs) / 1000).toInt()
                GpEpisodeAction(
                    feedUrl, audio, GpEpisodeAction.PLAY, guid = guid, timestamp = time, device = account.deviceId,
                    started = if (total != null) position else null, position = position, total = total,
                )
            }
        }
        actions.chunked(UPLOAD_CHUNK).forEach { api.uploadEpisodeActions(server, it) }
        if (add.size + remove.size + actions.size > 0) {
            Log.i(TAG, "Sent ${add.size} added, ${remove.size} removed subscriptions and ${actions.size} episode actions")
        }
        return encodeState(current)
    }

    override suspend fun pull(state: String, firstSync: Boolean): ChannelPull {
        val (server, account) = server()
        val current = decodeState(state)
        val records = ArrayList<SyncRecord>()

        val subscriptions = api.subscriptionChanges(server, account.deviceId, current.subscriptionsSince)
        val now = clock.now()
        val arriving = HashSet<String>()
        val endedHere = ArrayList<String>()
        for (url in subscriptions.add.filter { it.isWebAddress() }) {
            val key = current.keyOf(url)
            val record = dao.record(SyncKind.FEED.name, key)
            val existing = record?.takeUnless { it.deleted }
            val base = FeedPayload.serializer().decodeOrNull(existing?.payload)
            // The first exchange gets the server's whole list without times: it only says the subscription was there once. Ended or
            // archived here (or on another device of this user) since then, it stays so; otherwise reconnecting an account that
            // still lists it would bring it back (review6 9.27). A later exchange only gets what was added since, and that wins.
            if (firstSync && (record?.deleted == true || base?.archived == true)) {
                endedHere += url
                continue
            }
            arriving += key
            // A state of another device waiting here keeps its settings (review6 XN10); only a bare address takes the defaults here.
            val payload = base?.copy(archived = false) ?: FeedPayload(url, addressOnly = true)
            records += SyncRecord(SyncKind.FEED, key, now, false, ID, FeedPayload.serializer().encode(payload))
        }
        // A decision here, not an empty device (D4): once the list is read, the account no longer lists them either, so the server and
        // its other apps agree with this device (user, 2026-12-04). Right away, not with the next exchange: an app subscribing again
        // meanwhile would be overruled. Failing, the exchange fails and the next one is a first one again.
        if (endedHere.isNotEmpty()) {
            api.uploadSubscriptionChanges(server, account.deviceId, emptyList(), endedHere.distinct())
            Log.i(TAG, "Removed ${endedHere.size} subscriptions ended or archived here from the account")
        }
        for (url in subscriptions.remove) {
            val key = current.keyOf(url)
            // Removed elsewhere is archived here (D3): progress and settings stay. Unknown here: nothing to do.
            val existing = dao.record(SyncKind.FEED.name, key)?.takeUnless { it.deleted } ?: continue
            val base = FeedPayload.serializer().decodeOrNull(existing.payload) ?: continue
            // Archived already (also the echo of the removal above): nothing new.
            if (base.archived) continue
            records += SyncRecord(SyncKind.FEED, key, now, false, ID, FeedPayload.serializer().encode(base.copy(archived = true)))
        }

        val here = reader.names().feedIds.keys
        val full = firstSync || now - current.lastFullPullAt > FULL_PULL_MS || !current.knownFeeds.containsAll(here)
        val since = if (full) 0 else (current.actionsSince - OVERLAP_S).coerceAtLeast(0)
        val (fetched, until) = fetchActions(server, since, aggregated = full)
        val ownDevice = account.deviceId
        val incoming = fetched.filter { it.device != ownDevice }
        val (progress, unmatched) = toRecords(current.unmatched + incoming, current, arriving)
        records += progress

        // From now on the records with this origin came (also) from this account.
        settings.setGpodderOrigin(account.key)
        val next = current.copy(
            subscriptionsSince = subscriptions.timestamp,
            actionsSince = maxOf(until, current.actionsSince),
            lastFullPullAt = if (full) now else current.lastFullPullAt,
            unmatched = unmatched,
            knownFeeds = here,
        )
        return ChannelPull(records, encodeState(next))
    }

    /** Assigns what waited for its episode; the subscriptions of this pull have been applied by now. */
    override suspend fun afterApply(state: String): ChannelPull {
        val current = decodeState(state)
        if (current.unmatched.isEmpty()) return ChannelPull(emptyList(), state)
        val (records, unmatched) = toRecords(current.unmatched, current, arriving = emptySet())
        return ChannelPull(records, encodeState(current.copy(unmatched = unmatched)))
    }

    /** Pages through the actions since [since]; returns them and the `since` for next time. */
    private suspend fun fetchActions(server: GpodderServer, since: Long, aggregated: Boolean): Pair<List<GpEpisodeAction>, Long> {
        val all = ArrayList<GpEpisodeAction>()
        var from = since
        repeat(MAX_PAGES) {
            val page = api.episodeActions(server, from, aggregated)
            all += page.actions
            // gpodder.net answers at most 1000 actions and then names the time of the last one instead of its own: the next page starts
            // there (that second comes twice). Otherwise the answer's time is past all its actions, and that was all.
            val last = page.actions.maxOfOrNull { it.timestampMs ?: 0 }?.div(1000) ?: return all to page.timestamp
            if (page.timestamp > last || page.timestamp <= from) return all to page.timestamp
            from = page.timestamp
        }
        return all to from
    }

    /**
     * The newest `play`/`new` action per episode as progress records; actions of subscriptions that exist here (or are just
     * [arriving]) whose episode is unknown come back as unmatched. Others (subscriptions not here) are dropped.
     */
    private suspend fun toRecords(
        actions: List<GpEpisodeAction>,
        state: GpodderState,
        arriving: Set<String>,
    ): Pair<List<SyncRecord>, List<GpEpisodeAction>> {
        val names = reader.names()
        val pendingFeeds = dao.recordsOf(SyncKind.FEED.name).filter { !it.deleted && it.pending && !it.givenUp }.map { it.key }.toSet()
        val matchers = HashMap<String, EpisodeMatcher>()
        val latest = actions
            .filter { it.action == GpEpisodeAction.PLAY || it.action == GpEpisodeAction.NEW }
            .filter { it.timestampMs != null }
            .groupBy { it.podcast to it.episode }
            .map { (_, list) -> list.maxBy { it.timestampMs!! } }

        val records = ArrayList<SyncRecord>()
        val unmatched = ArrayList<GpEpisodeAction>()
        val newest = HashMap<String, SyncRecord>()
        for (action in latest) {
            val feedKey = state.keyOf(action.podcast)
            val feedId = names.feedIds[feedKey]
            if (feedId == null) {
                if (feedKey in arriving || feedKey in pendingFeeds) unmatched += action
                continue
            }
            val matcher = matchers.getOrPut(feedId) { EpisodeMatcher(podcastDao.episodeAudio(feedId)) }
            val remoteId = matcher.match(action.guid, action.episode)
            if (remoteId == null) {
                unmatched += action
                continue
            }
            val changedAt = action.timestampMs!!
            val key = SyncKeys.item(SyncKeys.feedScope(feedKey), remoteId)
            if ((newest[key]?.changedAt ?: Long.MIN_VALUE) >= changedAt) continue
            val base = ProgressPayload.serializer().decodeOrNull(dao.record(SyncKind.PROGRESS.name, key)?.payload)
                ?: ProgressPayload(positionMs = 0, durationMs = 0)
            val payload = when (action.action) {
                GpEpisodeAction.NEW -> base.copy(positionMs = 0, finished = false, finishedAt = null)
                else -> {
                    val duration = action.total?.takeIf { it > 0 }?.let { it * 1000L } ?: base.durationMs
                    val position = (action.position ?: 0).coerceAtLeast(0) * 1000L
                    val finished = isFinishedAt(position, duration, isEpisode = true, stopped = true)
                    base.copy(
                        positionMs = position,
                        durationMs = duration,
                        finished = finished,
                        finishedAt = if (finished) base.finishedAt ?: changedAt else null,
                        hidden = false,
                    )
                }
            }
            newest[key] = SyncRecord(SyncKind.PROGRESS, key, changedAt, false, ID, ProgressPayload.serializer().encode(payload))
        }
        records += newest.values
        val cutoff = clock.now() - SyncMerge.PENDING_TTL_MS
        val kept = unmatched.filter { (it.timestampMs ?: 0) > cutoff }.sortedByDescending { it.timestampMs }.take(MAX_UNMATCHED)
        return records to kept
    }

    private fun GpodderState.keyOf(url: String): String = SyncKeys.feedKey(url).let { aliases[it] ?: it }

    private fun String.isWebAddress() = startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)

    private fun decodeState(text: String): GpodderState = GpodderState.serializer().decodeOrNull(text.ifEmpty { null }) ?: GpodderState()

    private fun encodeState(state: GpodderState): String = GpodderState.serializer().encode(state)

    companion object {
        const val ID = "gpodder"

        /** Once a week all actions again: the servers filter by the time an action carries, not by when it arrived. */
        const val FULL_PULL_MS = 7L * 24 * 60 * 60_000

        /** Every fetch reaches back this far (seconds), for actions another device sent late. */
        const val OVERLAP_S = 3L * 24 * 60 * 60
        const val MAX_PAGES = 50
        const val UPLOAD_CHUNK = 500
        const val MAX_UNMATCHED = 2000
        private const val TAG = "GpodderChannel"
    }
}
