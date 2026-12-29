package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.common.normalizeForMerge
import de.kleinabersmart.earloft.core.data.spoken.ResumeRule
import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import kotlin.math.abs

/** Where a chapter of the feed starts in the audio file, and the file's chapter it corresponds to (`null` if there is none). */
internal class PlacedChapter(val startMs: Long, val inFile: LocalBookChapter?)

/**
 * Finds the feed's chapters [known] in the audio file's [file] (both ordered by start), one entry for each of [known]. Advertising
 * inserted by the server shifts the chapters in the file, each one by what was inserted before it, so they are matched by title.
 * One without a match moves along with the one before it and may still match by time. `null` if fewer than half correspond or the
 * order would change: then the file describes something else, and the feed's list stays as it is.
 */
internal fun placeInFile(known: List<BookChapterEntity>, file: List<LocalBookChapter>): List<PlacedChapter>? {
    if (known.isEmpty() || file.isEmpty()) return null
    val fileTitles = file.map { it.title.normalizeForMerge() }
    val matches = IntArray(known.size) { NONE }
    var next = 0
    known.forEachIndexed { index, chapter ->
        val title = chapter.title.normalizeForMerge().ifEmpty { return@forEachIndexed }
        val found = (next until file.size).firstOrNull { fileTitles[it] == title } ?: return@forEachIndexed
        matches[index] = found
        next = found + 1
    }
    var shift = 0L
    var previous = NONE
    val placed = known.mapIndexed { index, chapter ->
        if (matches[index] == NONE) {
            val before = (index + 1 until known.size).firstOrNull { matches[it] != NONE }?.let { matches[it] } ?: file.size
            matches[index] = (previous + 1 until before).firstOrNull { abs(file[it].startMs - (chapter.startMs + shift)) <= SAME_START_MS } ?: NONE
        }
        val match = matches[index].takeIf { it != NONE }?.let(file::get)
        if (match != null) {
            previous = matches[index]
            shift = match.startMs - chapter.startMs
        }
        PlacedChapter(match?.startMs ?: (chapter.startMs + shift), match)
    }
    if (placed.count { it.inFile != null } * 2 < known.size) return null
    if (placed.zipWithNext().any { (a, b) -> b.startMs <= a.startMs }) return null
    return placed
}

/**
 * What changed when the chapters of the audio file were adopted (`PodcastRepository.adoptFileChapters`). Without arguments: only
 * pictures or titles, no position moves.
 */
class AdoptedChapters(
    private val shift: ((positionMs: Long) -> Long)? = null,
    /** The saved position, if it is not known to belong to the previous times: it stays as it is. */
    private val otherVersionAtMs: Long? = null,
) {
    /**
     * Where the player goes on in this file if it was sent to [positionMs] by the previous chapter times: the resumed position, or a
     * chapter chosen in the list.
     */
    fun positionOf(positionMs: Long): Long = when {
        shift == null -> positionMs
        otherVersionAtMs != null && abs(positionMs - otherVersionAtMs) <= RESUMED_WITHIN_MS -> positionMs
        else -> shift(positionMs)
    }

    private companion object {
        /** The player resumes this close to the saved position at most: the resume rule rewinds, and it is saved every 15 s. */
        val RESUMED_WITHIN_MS = ResumeRule.REWIND_CHOICES.max() * 1000L + 5_000L
    }
}

/**
 * The spot [positionMs] of the chapters [known] in a file that has them at [placed] and ends at [fileEndMs]: as far into the same
 * chapter. If the chapter itself became longer or shorter, advertising was inserted or removed somewhere in it, before or after the
 * spot; of the two possible positions the earlier one applies, so that something is heard twice rather than missed. For the same reason
 * the beginning stays the beginning if the first chapter starts later in the file: an episode just started isn't sent past what the
 * server put before it.
 */
internal fun shiftedPosition(positionMs: Long, known: List<BookChapterEntity>, placed: List<PlacedChapter>, fileEndMs: Long): Long {
    if (positionMs < BEGINNING_MS && positionMs < placed.first().startMs) return positionMs
    val index = known.indexOfLast { it.startMs <= positionMs }
    if (index < 0) return positionMs.coerceAtMost(placed.first().startMs)
    val start = placed[index].startMs
    val fromStart = start + (positionMs - known[index].startMs)
    val end = placed.getOrNull(index + 1)?.startMs ?: fileEndMs
    val fromEnd = end - (known[index].endMs - positionMs)
    return minOf(fromStart, fromEnd).coerceAtLeast(start)
}

/**
 * Whether a position saved together with the file length [savedLengthMs] refers to the times of [known]. It doesn't if it was saved
 * while the feed's times were shown for a file with advertising, or by another device that has another version. The length tells: it is
 * that of the played file ([ofPlayedFile]) the times are from, or it differs from the new file by as much as the chapters move.
 */
internal fun isPositionIn(
    known: List<BookChapterEntity>,
    ofPlayedFile: Boolean,
    savedLengthMs: Long,
    placed: List<PlacedChapter>,
    fileEndMs: Long,
): Boolean {
    if (ofPlayedFile && abs(savedLengthMs - known.last().endMs) <= SAME_LENGTH_MS) return true
    val moved = placed.last().startMs - known.last().startMs
    return abs(fileEndMs - savedLengthMs - moved) <= SAME_LENGTH_MS
}

/** Up to here an episode counts as just started: the player may already be playing when it knows the chapters of the file. */
private const val BEGINNING_MS = 5_000L

/** Feeds round the length to seconds, and the last chapter may end shortly before the file; no advertisement is this short. */
private const val SAME_LENGTH_MS = 3_000L

/** Starts this close together are the same chapter; also the smallest shift worth storing. */
internal const val SAME_START_MS = 2_000L

private const val NONE = -1
