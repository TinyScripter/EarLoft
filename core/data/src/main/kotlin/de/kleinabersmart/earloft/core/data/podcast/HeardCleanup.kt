package de.kleinabersmart.earloft.core.data.podcast

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** A downloaded episode marked as played: when it was played to the end, when its file was finished and its size. */
data class HeardDownload(val bookId: Long, val finishedAt: Long, val downloadedAt: Long, val sizeBytes: Long = 0)

/**
 * How long "Delete played: immediately" waits after "Played": until then, "Undo" in the snackbar can bring the episode back, and
 * its download should still be there (review D22). Longer than a long snackbar, even with extended time for accessibility.
 */
const val HEARD_UNDO_GRACE_MS = 30_000L

/**
 * Episodes whose download should be deleted: played to the end **after** the download, and that at least [afterDays]
 * days ago. 0 means immediately (after [HEARD_UNDO_GRACE_MS]), a negative value ([PodcastSettings.DELETE_HEARD_NEVER]) never. Anyone who
 * downloads an already played episode by hand keeps it until they have played it to the end again.
 */
fun expiredHeardDownloads(heard: List<HeardDownload>, afterDays: Int, now: Long): List<Long> {
    if (afterDays < 0) return emptyList()
    val after = maxOf(afterDays * DAY_MS, HEARD_UNDO_GRACE_MS)
    return heard
        .filter { it.finishedAt > it.downloadedAt && now - it.finishedAt >= after }
        .map { it.bookId }
}

/**
 * Played episodes whose download goes so the episodes take at most [targetBytes] (the storage limit minus what the running
 * downloads still need) instead of [usedBytes]: the one played longest ago first, regardless of "Delete downloads of heard
 * episodes". The same as for [expiredHeardDownloads] stays: one played less than [HEARD_UNDO_GRACE_MS] ago, and one downloaded
 * again after it was played. Unplayed episodes never go, so the result may not reach the target.
 */
fun heardDownloadsOverLimit(heard: List<HeardDownload>, usedBytes: Long, targetBytes: Long, now: Long): List<Long> {
    var used = usedBytes
    val removed = mutableListOf<Long>()
    for (episode in heard.sortedWith(compareBy({ it.finishedAt }, { it.bookId }))) {
        if (used <= targetBytes) break
        if (episode.finishedAt <= episode.downloadedAt || now - episode.finishedAt < HEARD_UNDO_GRACE_MS) continue
        removed += episode.bookId
        used -= episode.sizeBytes
    }
    return removed
}
