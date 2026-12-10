package de.kleinabersmart.earloft.wear.download

import de.kleinabersmart.earloft.core.database.model.WearCandidateRow
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.wearsync.WearQuality
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto

/** A song to be downloaded: the chosen server source and its estimated size. */
data class PlannedDownload(val songId: Long, val sourceUid: String, val estimatedBytes: Long, val pinnedBy: String)

/** [toQueue] fits into storage, [missing] tracks do not (Wear concept 8.1). */
data class DownloadPlan(val toQueue: List<PlannedDownload>, val missing: Int)

/**
 * Queues downloads in the given order as long as they fit under [budgetBytes]. The first track that no
 * longer fits ends it: this keeps the order of the selections, and nothing is deleted or moved ahead
 * without asking.
 */
fun planWithinBudget(ordered: List<PlannedDownload>, budgetBytes: Long): DownloadPlan {
    val fitting = takeWithinBudget(ordered, budgetBytes) { it.estimatedBytes }
    return DownloadPlan(fitting, missing = ordered.size - fitting.size)
}

/** The leading entries of [ordered] as long as their sizes ([bytes]) together fit under [budgetBytes]. */
fun <T> takeWithinBudget(ordered: List<T>, budgetBytes: Long, bytes: (T) -> Long): List<T> {
    var remaining = budgetBytes
    return ordered.takeWhile { item ->
        val size = bytes(item)
        (size <= remaining).also { if (it) remaining -= size }
    }
}

/**
 * Estimated size of a podcast episode (Wear concept 16.1): duration × 128 kbit/s, as many feeds offer. Without a duration
 * (the feed gave none) one hour.
 */
fun estimateEpisodeBytes(durationMs: Long): Long = (durationMs.takeIf { it > 0 } ?: UNKNOWN_EPISODE_MS) * EPISODE_BYTES_PER_MS

private const val UNKNOWN_EPISODE_MS = 3_600_000L
private const val EPISODE_BYTES_PER_MS = 16L // 128 kbit/s

/**
 * How much may still be queued: enough that [WearSettingsDto.minFreeBytes] stays free and the
 * fixed limit [WearSettingsDto.storageLimitBytes] (if set) is not exceeded. [reservedBytes]
 * are downloads already queued but not yet written.
 */
fun downloadBudget(settings: WearSettingsDto, freeBytes: Long, doneBytes: Long, reservedBytes: Long): Long {
    val byFreeSpace = freeBytes - settings.minFreeBytes
    val byLimit = settings.storageLimitBytes?.let { it - doneBytes } ?: Long.MAX_VALUE
    return minOf(byFreeSpace, byLimit) - reservedBytes
}

/**
 * Whether the planner should run again because there is room for what the storage kept out; Android reports no freed space,
 * so every status report asks. After a transfer ran into a full storage ([storageFull]) as soon as downloads have room
 * again; with titles the planner left out ([missingForStorage]) once the budget has grown by [growthBytes] over
 * [previousBudget] ([budgetReference]), or on the first report of the process ([previousBudget] `null`). The planner itself
 * checks every title against the budget, so a title that still doesn't fit stays out.
 */
fun shouldReplanForRoom(budget: Long, storageFull: Boolean, missingForStorage: Int, previousBudget: Long?, growthBytes: Long): Boolean =
    budget > 0 && (storageFull || (missingForStorage > 0 && (previousBudget == null || budget - previousBudget >= growthBytes)))

/**
 * The budget the growth for [shouldReplanForRoom] is measured from: the one at the last planning, or a lower one since then.
 * Taking every report's budget instead, space freed in steps below the growth threshold never added up (review H46).
 */
fun budgetReference(previousReference: Long?, budget: Long, replanned: Boolean): Long =
    if (replanned || previousReference == null || budget < previousReference) budget else previousReference

/**
 * Whether at least one waiting download still fits under [budgetBytes] when the job starts. Storage may have shrunk
 * between planning and start (other apps, covers, system data); then a start with a foreground notification and
 * Wi-Fi request is not worth it. Without waiting downloads there is nothing to check.
 */
fun hasRoomForAny(pendingEstimates: List<Long>, budgetBytes: Long): Boolean =
    pendingEstimates.isEmpty() || pendingEstimates.min() <= budgetBytes

/**
 * Estimated size of the file. Opus: duration × 128 kbit/s + 3 % container; original: [knownOriginalBytes] (the size a
 * transfer reported when it did not fit, [WatchState.songSize]), the size of the source, otherwise from the bitrate
 * (default 320 kbit/s). Sources that can't transcode always deliver the original, whatever the quality.
 */
fun estimateBytes(candidate: WearCandidateRow, quality: WearQuality, knownOriginalBytes: Long? = null): Long = when {
    candidate.sourceType.deliversOriginal || quality == WearQuality.ORIGINAL ->
        knownOriginalBytes ?: candidate.sizeBytes ?: (candidate.durationMs * (candidate.bitRate ?: DEFAULT_KBIT) / BITS_PER_BYTE)
    else -> (candidate.durationMs * OPUS_BYTES_PER_MS * OPUS_OVERHEAD).toLong()
}

/**
 * Whether a download from this source is always the original file: the phone sends it as it is (Wear concept 8.4), and a WebDAV
 * share has nothing that could transcode (WebDAV concept 3.7).
 */
private val SourceType.deliversOriginal: Boolean
    get() = when (this) {
        SourceType.PHONE, SourceType.WEBDAV, SourceType.LOCAL -> true
        SourceType.SUBSONIC, SourceType.JELLYFIN, SourceType.EMBY, SourceType.PLEX -> false
    }

/**
 * Rough duration in minutes of transferring [bytes] via the phone (rounded up, at least 1). The channel runs over
 * Bluetooth; a conservative throughput is enough for "approx. n min" (real values can only be checked on the Pixel Watch).
 */
fun estimatePhoneTransferMinutes(bytes: Long): Int =
    ((bytes + PHONE_BYTES_PER_MINUTE - 1) / PHONE_BYTES_PER_MINUTE).coerceAtLeast(1).toInt()

private const val PHONE_BYTES_PER_MINUTE = 100L * 1024 * 60 // approx. 100 KB/s (Pixel Watch 3: 92–102 KB/s, 2026-11-16)
private const val OPUS_BYTES_PER_MS = 128.0 / 8 // 128 kbit/s = 16 bytes per millisecond
private const val OPUS_OVERHEAD = 1.03
private const val DEFAULT_KBIT = 320
private const val BITS_PER_BYTE = 8
