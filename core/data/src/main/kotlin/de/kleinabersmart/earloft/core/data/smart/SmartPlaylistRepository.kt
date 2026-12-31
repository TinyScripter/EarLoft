package de.kleinabersmart.earloft.core.data.smart

import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import de.kleinabersmart.earloft.core.data.repository.toSong
import de.kleinabersmart.earloft.core.data.sync.mergeKey
import de.kleinabersmart.earloft.core.data.sync.SyncActivity
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.dao.DownloadDao
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistDao
import de.kleinabersmart.earloft.core.database.dao.SmartPlaylistQueryBuilder
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.model.SmartPlaylistCandidateRow
import de.kleinabersmart.earloft.core.model.DownloadPins
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.SmartPlaylistContents
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Dynamic playlists (`music_additions.md` 1): stored rules ([SmartPlaylistSpecJson]) and their songs right now. Only songs that can
 * play at the moment ([SmartPlaylistAvailability], decision E4), except for downloading.
 */
@Singleton
class SmartPlaylistRepository @Inject constructor(
    private val database: EarLoftDatabase,
    private val dao: SmartPlaylistDao,
    private val downloadDao: DownloadDao,
    private val availability: SmartPlaylistAvailability,
    private val syncActivity: SyncActivity,
) {
    /** For tests: the time the rules count days back from. */
    internal var clock: () -> Long = System::currentTimeMillis

    fun observeAll(): Flow<List<SmartPlaylist>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    fun observe(id: Long): Flow<SmartPlaylist?> = dao.observe(id).map { it?.toModel() }

    suspend fun get(id: Long): SmartPlaylist? = dao.get(id)?.toModel()

    suspend fun getAll(): List<SmartPlaylist> = dao.getAll().map { it.toModel() }

    /** Whether songs of some servers are left out right now (the editor says so next to its count). */
    fun restricted(): Flow<Boolean> = availability.reachableSources().map { it != null }.distinctUntilChanged()

    /** A moment to count the list of playlists again ([recounts]), with the servers that can play right now ([summary]). */
    class Recount(val reachable: Set<String>?)

    /**
     * When the list of playlists counts its songs again (concept 1.4): at once, whenever the availability changes and after every
     * full sync – not after every played song or download, which with many playlists over a large library would query all of them
     * while music plays. Every emission is a new [Recount], also with the same availability. The first one comes at once, even while
     * a sync runs: a file share's long first scan would otherwise leave the counts and the editor's preview empty for an hour.
     */
    fun recounts(): Flow<Recount> {
        val syncsDone = syncActivity.count.map { it == 0 }.distinctUntilChanged().withIndex().filter { (index, idle) -> index == 0 || idle }
        return combine(availability.reachableSources(), syncsDone) { reachable, _ -> Recount(reachable) }
    }

    /** The key an artist rule stores for the artist shown as [name] (`artists.normName`, as the sync builds it). */
    fun artistKey(name: String): String = name.mergeKey()

    /** @return its ID. The [spec] needs a rule or a limit (decision E5). */
    suspend fun create(name: String, spec: SmartPlaylistSpec): Long {
        require(spec.isComplete) { "A smart playlist needs a rule or a limit" }
        val now = clock()
        return dao.insert(
            SmartPlaylistEntity(
                name = name.trim().ifEmpty { error("A smart playlist needs a name") },
                specJson = SmartPlaylistSpecJson.encode(spec),
                updatedAt = now,
                backupKey = UUID.randomUUID().toString(),
            ),
        )
    }

    /**
     * Other rules choose the songs to keep downloaded anew; a random order can't be kept up to date, so that is switched off.
     * @return `false` if it no longer exists.
     */
    suspend fun update(id: Long, name: String, spec: SmartPlaylistSpec): Boolean {
        require(spec.isComplete) { "A smart playlist needs a rule or a limit" }
        val trimmed = name.trim().ifEmpty { error("A smart playlist needs a name") }
        return database.withTransaction {
            val updated = dao.update(id, trimmed, SmartPlaylistSpecJson.encode(spec), clock()) > 0
            if (updated && !spec.canDownload) setKeepDownloaded(id, false)
            updated
        }
    }

    /**
     * Whether the songs of the smart playlist are downloaded and kept up to date ([refreshSelections]). What a download already
     * fetched goes over to the automation, and stays as a snapshot when switched off. Nothing for a random order.
     */
    suspend fun setKeepDownloaded(id: Long, keep: Boolean) {
        database.withTransaction {
            val current = dao.get(id)?.toModel() ?: return@withTransaction
            if (current.keepDownloaded == keep || (keep && !current.spec.canDownload)) return@withTransaction
            dao.setKeepDownloaded(id, keep)
            val snapshot = DownloadPins.smartPlaylist(id)
            val kept = DownloadPins.smartPlaylistKept(id)
            if (keep) downloadDao.repinAll(snapshot, kept) else downloadDao.repinAll(kept, snapshot)
        }
    }

    /** The smart playlists kept up to date, on every change of their rules or of the switch. */
    fun observeKept(): Flow<List<SmartPlaylist>> = observeAll().map { all -> all.filter { it.keepDownloaded } }.distinctUntilChanged()

    /**
     * The songs the smart playlist keeps downloaded, without those whose download the user removed; `null` while it isn't kept up to
     * date or its songs weren't chosen yet.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSelection(id: Long): Flow<List<Long>?> =
        dao.observe(id).map { it != null && it.keepDownloaded && it.selectedAt > 0 }.distinctUntilChanged()
            .flatMapLatest { chosen -> if (chosen) dao.observeSelection(id) else flowOf(null) }

    /**
     * Chooses the songs of the smart playlists kept up to date again where that is due: after [SELECTION_INTERVAL_MS], or at once when
     * the switch or the rules changed. In between the choice stays, so a song isn't deleted right after it was played. Rules this
     * version can't read (completely) choose nothing: without the unknown rule too many songs would match.
     * @return the IDs of those with a choice, in the order the music limit serves them. The others' downloads are to be left alone.
     */
    suspend fun refreshSelections(): List<Long> {
        val now = clock()
        dao.getKept().filter { it.selectedAt <= now - SELECTION_INTERVAL_MS || it.selectedAt > now }.forEach { due ->
            // One transaction: the chosen songs must still exist when they are stored, and the rules still be the same.
            database.withTransaction {
                val spec = dao.get(due.smartPlaylistId)?.takeIf { it.keepDownloaded }?.toModel()?.spec ?: return@withTransaction
                if (!spec.isComplete || !spec.canDownload || spec.hasUnknownRules) return@withTransaction
                val songIds = dao.candidates(SmartPlaylistQueryBuilder.candidates(spec, now)).map { it.songId }
                dao.replaceSelection(due.smartPlaylistId, songIds, now)
                Log.i(TAG, "Smart playlist ${due.smartPlaylistId} keeps ${songIds.size} songs")
            }
        }
        return keptWithSelection()
    }

    /** See [refreshSelections], without choosing anew. */
    suspend fun keptWithSelection(): List<Long> = dao.getKept().filter { it.selectedAt > 0 }.map { it.smartPlaylistId }

    /** The songs chosen for the smart playlist, in its order. */
    suspend fun getSelection(id: Long): List<Long> = dao.getSelection(id)

    /**
     * Changes only the name: the stored rules stay as they are, also those this version can't read (unreadable, or a sort of a
     * newer version), which re-encoding would lose or refuse.
     */
    suspend fun rename(id: Long, name: String): Boolean {
        val trimmed = name.trim().ifEmpty { error("A smart playlist needs a name") }
        return dao.rename(id, trimmed, clock()) > 0
    }

    /**
     * Deletes it; what its download fetched stays, as manual downloads (like deleting a playlist). Otherwise a later smart playlist
     * with the same ID would take the pin over and remove them with its own download.
     */
    suspend fun delete(id: Long) {
        database.withTransaction {
            dao.delete(id)
            downloadDao.repinAll(DownloadPins.smartPlaylist(id), DownloadPins.MANUAL)
            downloadDao.repinAll(DownloadPins.smartPlaylistKept(id), DownloadPins.MANUAL)
        }
    }

    /**
     * The songs of [spec] while observed: again after every change of what they depend on (listening history only if the rules or
     * the order use it, downloads only while restricted to what can play), at most every few seconds during a sync. [seed] keeps a
     * random order stable while the screen is open.
     */
    fun songs(spec: SmartPlaylistSpec, seed: Long): Flow<List<Song>> = contents(spec, seed, withMatches = false).map { it.songs }

    /**
     * Like [songs], together with the IDs of all songs matching right now, also those that can't play at the moment: a download
     * fetches those, so its status counts them (none for a random order, which can't be downloaded). With everything reachable these
     * are the songs' IDs, otherwise a second query.
     */
    fun contents(spec: SmartPlaylistSpec, seed: Long): Flow<SmartPlaylistContents> = contents(spec, seed, withMatches = spec.canDownload)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun contents(spec: SmartPlaylistSpec, seed: Long, withMatches: Boolean): Flow<SmartPlaylistContents> {
        if (!spec.isComplete) return flowOf(SmartPlaylistContents(emptyList(), emptyList()))
        return availability.reachableSources().flatMapLatest { reachable ->
            val tables = SmartPlaylistDao.tablesOf(spec.usesHistory, restricted = reachable != null)
            syncActivity.throttle(database.invalidationTracker.createFlow(*tables).conflate()).map {
                val songs = load(spec, seed, reachable)
                val matches = when {
                    !withMatches -> emptyList()
                    reachable == null -> songs.map { it.id }
                    else -> dao.candidates(SmartPlaylistQueryBuilder.candidates(spec, clock())).map { row -> row.songId }
                }
                SmartPlaylistContents(songs, matches, restricted = reachable != null)
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    /** The songs of the smart playlist right now, for playing (Android Auto, voice); a random order with a new [seed] each time. */
    suspend fun songsNow(id: Long, seed: Long = Random.nextLong()): List<Song> {
        val spec = get(id)?.spec?.takeIf { it.isComplete } ?: return emptyList()
        return withContext(Dispatchers.IO) { load(spec, seed, availability.current()) }
    }

    /** Number and duration of the songs of [spec] right now (editor preview, list of playlists). */
    suspend fun summary(spec: SmartPlaylistSpec, seed: Long = 0): SmartPlaylistSummary =
        if (spec.isComplete) summary(spec, availability.current(), seed) else SmartPlaylistSummary(0, 0)

    /** Like [summary], with the servers that can play already known ([Recount.reachable]). */
    suspend fun summary(spec: SmartPlaylistSpec, reachable: Set<String>?, seed: Long = 0): SmartPlaylistSummary = withContext(Dispatchers.IO) {
        if (!spec.isComplete) return@withContext SmartPlaylistSummary(0, 0)
        val now = clock()
        val started = SystemClock.elapsedRealtime()
        if (spec.sort == SmartPlaylistSort.RANDOM && spec.limit != null) {
            val chosen = shuffled(dao.candidates(SmartPlaylistQueryBuilder.candidates(spec, now, reachable)), seed, spec.limit)
            SmartPlaylistSummary(chosen.size, chosen.sumOf { it.durationMs })
        } else {
            dao.summary(SmartPlaylistQueryBuilder.summary(spec, now, reachable)).let { SmartPlaylistSummary(it.songCount, it.durationMs) }
        }.also { logTime("Counted", it.songCount, spec, reachable, started) }
    }

    /**
     * The songs a download of the smart playlist fetches: all current matches, also those that can't play right now (they are what
     * the download is for). `null` for a random order (decision E6) or if it doesn't exist.
     */
    suspend fun songIdsToDownload(id: Long): List<Long>? {
        val spec = get(id)?.spec ?: return null
        return songIdsToDownload(spec)
    }

    /** Like above, for rules that aren't saved yet. */
    suspend fun songIdsToDownload(spec: SmartPlaylistSpec): List<Long>? {
        if (!spec.isComplete || !spec.canDownload) return null
        return withContext(Dispatchers.IO) { dao.candidates(SmartPlaylistQueryBuilder.candidates(spec, clock())).map { it.songId } }
    }

    /** One query; a random order: the IDs, shuffled, then the rows of the chosen ones. */
    private suspend fun load(spec: SmartPlaylistSpec, seed: Long, reachable: Set<String>?): List<Song> {
        val now = clock()
        val started = SystemClock.elapsedRealtime()
        if (spec.sort != SmartPlaylistSort.RANDOM) {
            return dao.songs(SmartPlaylistQueryBuilder.songs(spec, now, reachable)).map { it.toSong() }
                .also { logTime("Loaded", it.size, spec, reachable, started) }
        }
        val chosen = shuffled(dao.candidates(SmartPlaylistQueryBuilder.candidates(spec, now, reachable)), seed, spec.limit).map { it.songId }
        val rows = chosen.chunked(MAX_ARGS).flatMap { dao.songRows(it) }.associateBy { it.songId }
        return chosen.mapNotNull { rows[it]?.toSong() }.also { logTime("Loaded", it.size, spec, reachable, started) }
    }

    /** How long a query took, like the sync's durations: large libraries are where it matters (`music_additions.md` Etappe 3). */
    private fun logTime(what: String, songs: Int, spec: SmartPlaylistSpec, reachable: Set<String>?, started: Long) {
        val restricted = if (reachable != null) ", restricted" else ""
        Log.d(TAG, "$what $songs songs (${spec.sort}$restricted) in ${SystemClock.elapsedRealtime() - started} ms")
    }

    private fun SmartPlaylistEntity.toModel() = SmartPlaylist(
        id = smartPlaylistId,
        name = name,
        spec = SmartPlaylistSpecJson.decode(specJson) ?: run {
            // Shows no songs (incomplete) instead of the whole library.
            Log.w(TAG, "Smart playlist $smartPlaylistId has unreadable rules")
            SmartPlaylistSpec()
        },
        updatedAt = updatedAt,
        keepDownloaded = keepDownloaded,
    )

    internal companion object {
        private const val TAG = "SmartPlaylists"

        /**
         * How long the songs kept downloaded stay chosen: about a day, but less than one, so that the daily sync doesn't find them
         * a few minutes too young.
         */
        const val SELECTION_INTERVAL_MS = 20 * 60 * 60 * 1000L

        /** IDs per query of the rows; below SQLite's 999 arguments of older Android versions. */
        private const val MAX_ARGS = 900
    }
}

/**
 * [candidates] in a random order given by [seed], then the first [limit]. Each song gets a fixed rank from its ID and the seed, so
 * while a list is open a song that starts or stops matching (a new favorite, a play) only appears or disappears at its place: the
 * others keep their order.
 */
internal fun shuffled(candidates: List<SmartPlaylistCandidateRow>, seed: Long, limit: Int?): List<SmartPlaylistCandidateRow> {
    val order = candidates.sortedBy { mix(it.songId xor seed) }
    return if (limit == null) order else order.take(limit)
}

/** SplitMix64's finalizer: spreads neighboring IDs over the whole range. */
private fun mix(value: Long): Long {
    var z = value + -0x61c8864680b583ebL
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    return z xor (z ushr 31)
}
