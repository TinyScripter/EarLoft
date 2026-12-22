package de.kleinabersmart.earloft.core.download

import de.kleinabersmart.earloft.core.database.dao.DownloadSizeRow
import de.kleinabersmart.earloft.core.database.dao.FavoriteSizeRow
import de.kleinabersmart.earloft.core.model.DownloadState

/** A song an automation wants, with what its download takes. */
internal data class SizedSong(val songId: Long, val bytes: Long)

/** The songs one automation wants under the music limit, in its order, and the pin its downloads carry. */
internal data class AutomationWish(val pin: String, val songs: List<SizedSong>)

/**
 * The music limit's choice (Settings → Music → Downloads, [DownloadSettings.musicLimitGb]): the automations' songs in the order of
 * [wishes] (favorites newest first, then the newest and most played albums, then whole servers, newest songs first) while they
 * fit into [budgetBytes], up to the first that doesn't. No smaller song after it fills the gap: what comes first stays complete
 * instead of single songs from further down. A song several automations want counts once, at its first place, and belongs to the
 * strongest of them ([strength], as without a limit). Songs in [fixed] are left out: the user's own downloads, which already take
 * their room, and songs the user removed.
 * @return the chosen songs with their pin, in the order they were chosen.
 */
internal fun planMusicLimit(
    wishes: List<AutomationWish>,
    fixed: Set<Long>,
    budgetBytes: Long,
    strength: (pin: String) -> Int,
): Map<Long, String> {
    val pins = HashMap<Long, String>()
    wishes.forEach { wish ->
        wish.songs.forEach { song ->
            val current = pins[song.songId]
            if (current == null || strength(wish.pin) > strength(current)) pins[song.songId] = wish.pin
        }
    }
    val chosen = LinkedHashMap<Long, String>()
    var left = budgetBytes
    for (song in wishes.asSequence().flatMap { it.songs }) {
        if (song.songId in fixed || song.songId in chosen) continue
        if (song.bytes > left) break
        left -= song.bytes
        chosen[song.songId] = pins.getValue(song.songId)
    }
    return chosen
}

/**
 * Bytes the music limit plans a song with that isn't downloaded yet: the size the server gave, otherwise the estimate
 * ([songBytes]) plus [ESTIMATE_MARGIN_PERCENT]: a file is larger than bit rate times duration (tags, embedded cover), and a song
 * planned too small would go over the limit once downloaded.
 */
internal fun plannedSongBytes(song: FavoriteSizeRow): Long {
    val bytes = songBytes(song.durationMs, song.sizeBytes, song.bitRate)
    return if ((song.sizeBytes ?: 0) > 0) bytes else bytes + bytes * ESTIMATE_MARGIN_PERCENT / 100
}

internal const val ESTIMATE_MARGIN_PERCENT = 10

/**
 * Room a download takes under the music limit: a finished one its file, a waiting or running one its size once known or an
 * estimate ([songBytes]), a failed one nothing.
 */
internal fun DownloadSizeRow.takenBytes(): Long = when (state) {
    DownloadState.DONE -> bytesTotal ?: 0
    DownloadState.QUEUED, DownloadState.RUNNING -> bytesTotal?.takeIf { it > 0 } ?: songBytes(durationMs, sizeBytes, bitRate)
    DownloadState.FAILED -> 0
}
