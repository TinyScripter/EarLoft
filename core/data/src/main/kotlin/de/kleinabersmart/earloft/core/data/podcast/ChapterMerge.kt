package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.common.normalizeForMerge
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

/** Starts this close together are the same chapter; also the smallest shift worth storing. */
internal const val SAME_START_MS = 2_000L

private const val NONE = -1
