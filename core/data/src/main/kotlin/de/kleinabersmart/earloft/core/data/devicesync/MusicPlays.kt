package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.data.backup.MusicBackup
import de.kleinabersmart.earloft.core.data.backup.key
import de.kleinabersmart.earloft.core.database.dao.AlbumName
import de.kleinabersmart.earloft.core.database.dao.BackupDao
import de.kleinabersmart.earloft.core.database.dao.PlayTime
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** A play by the key of its song; the same play on every device is the same [at] and [ms]. */
internal data class KeyedPlay(val song: UserSongKey, val at: Long, val ms: Long) {
    val time: PlayTime get() = PlayTime(at, ms)
}

/** The plays of one device in one month (`yyyy-MM`, UTC). */
internal data class MusicPlaysShare(val deviceId: String, val month: String, val plays: List<KeyedPlay>) {
    val key: String get() = SyncKeys.musicPlays(deviceId, month)
    val lastPlayedAt: Long? get() = plays.maxOfOrNull { it.at }
}

/** Records of [SyncKind.MUSIC_PLAYS] (`sync_konzept.md` 11). */
internal object MusicPlays {

    /** The month of a play ([SyncKeys.musicPlays]): UTC, so every device files it alike. */
    fun monthOf(at: Long): String = YearMonth.from(Instant.ofEpochMilli(at).atOffset(ZoneOffset.UTC)).toString()

    /** Start (inclusive) and end (exclusive) of a [monthOf]; `null` if malformed. */
    fun rangeOf(month: String): Pair<Long, Long>? = try {
        val start = YearMonth.parse(month)
        start.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() to
            start.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }

    /** [plays] as a record: each play once (the first of the same [KeyedPlay.time]), sorted by start. */
    fun payload(plays: Collection<KeyedPlay>): MusicPlaysPayload {
        val sorted = plays.distinctBy { it.time }.sortedWith(compareBy<KeyedPlay>({ it.at }, { it.ms }))
        val indices = LinkedHashMap<UserSongKey, Int>()
        val entries = sorted.map { play -> MusicPlay(indices.getOrPut(play.song) { indices.size }, play.at, play.ms) }
        return MusicPlaysPayload(indices.keys.map { it.toPlayed() }, entries)
    }

    /** The plays of a record; entries naming no song are left out. */
    fun plays(payload: MusicPlaysPayload): List<KeyedPlay> = payload.plays.mapNotNull { play ->
        payload.songs.getOrNull(play.song)?.let { KeyedPlay(it.toKey(), play.at, play.ms) }
    }

    /**
     * The plays of both, [preferred] first: a play in both keeps the song of [preferred]. Nothing gets lost: a play is an event, and
     * one missing on one side only means its song is not there (any more).
     */
    fun union(preferred: MusicPlaysPayload, other: MusicPlaysPayload): MusicPlaysPayload = payload(plays(preferred) + plays(other))

    private fun UserSongKey.toPlayed() = PlayedSong(albumArtist, album, disc, track, title, year)

    private fun PlayedSong.toKey() = UserSongKey(albumArtist, album, disc, track, title, year)
}

/**
 * The music listening history in the device sync ([SyncKind.MUSIC_PLAYS], `sync_konzept.md` 11): the plays here per device and
 * month, and the plays of other devices into `play_events` ([PlayEventEntity.deviceId]). A play that is here already (same start and
 * time listened, of whichever device) is not added again; one whose song is missing here is added once the song is ([repair]).
 */
@Singleton
class MusicPlaysSync @Inject constructor(
    private val backupDao: BackupDao,
    private val music: MusicBackup,
) {
    /** The songs as [repair] last saw them; `null` before the first time in this process. */
    private var repairedSongs: String? = null
    private val repairLock = Mutex()

    /** The plays here per device (this device's own as [ownDeviceId]) and month. */
    internal suspend fun shares(ownDeviceId: String): List<MusicPlaysShare> =
        backupDao.playEvents()
            .groupBy { (it.deviceId ?: ownDeviceId) to MusicPlays.monthOf(it.playedAt) }
            .map { (share, rows) -> MusicPlaysShare(share.first, share.second, rows.map { KeyedPlay(it.song.key, it.playedAt, it.listenedMs) }) }

    /**
     * Adds the plays of [deviceId] in [month] from [payload] that are not here and whose song is ([ownDeviceId]: this device's, they
     * become its own again). [albums]: the albums here, if already read. @return how many were added.
     */
    internal suspend fun apply(
        deviceId: String,
        month: String,
        payload: MusicPlaysPayload,
        ownDeviceId: String,
        albums: Set<AlbumName>? = null,
    ): Int {
        val (start, end) = MusicPlays.rangeOf(month) ?: return 0
        val known = backupDao.playsBetween(start, end).toHashSet()
        val missing = MusicPlays.plays(payload).filter { it.at >= start && it.at < end && it.time !in known }
        if (missing.isEmpty()) return 0
        val here = albums ?: backupDao.albumNames().toHashSet()
        // Only songs of albums that exist here are looked up: a whole server missing here costs no queries.
        val candidates = missing.filter { AlbumName(it.song.albumArtist, it.song.album) in here }
        if (candidates.isEmpty()) return 0
        val songIds = music.resolve(candidates.mapTo(HashSet()) { it.song })
        val device = deviceId.takeIf { it != ownDeviceId }
        val rows = candidates.mapNotNull { play ->
            songIds[play.song]?.let { PlayEventEntity(songId = it, playedAt = play.at, listenedMs = play.ms, deviceId = device) }
        }
        if (rows.isNotEmpty()) backupDao.insertPlayEvents(rows)
        return rows.size
    }

    /**
     * Applies [records] again if songs came or went since the last time (once per process at first): plays whose song was missing
     * are added once it is here, also those a removed song took along. @return how many plays were added.
     */
    internal suspend fun repair(records: List<SyncRecordEntity>, ownDeviceId: String): Int = repairLock.withLock {
        val songs = backupDao.songsFingerprint()
        if (songs == repairedSongs) return@withLock 0
        val albums = backupDao.albumNames().toHashSet()
        var added = 0
        for (record in records) {
            if (record.deleted) continue
            val (deviceId, month) = SyncKeys.splitListening(record.key) ?: continue
            val payload = MusicPlaysPayload.serializer().decodeOrNull(record.payload) ?: continue
            added += apply(deviceId, month, payload, ownDeviceId, albums)
        }
        repairedSongs = songs
        if (added > 0) Log.i(TAG, "$added plays of other devices added after the library changed")
        added
    }

    private companion object {
        const val TAG = "MusicPlaysSync"
    }
}
