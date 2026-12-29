package de.kleinabersmart.earloft.core.data.podcast

import de.kleinabersmart.earloft.core.database.entity.BookChapterEntity
import de.kleinabersmart.earloft.core.datasource.local.LocalBookChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterMergeTest {

    private fun feed(vararg chapters: Pair<String, Long>) =
        chapters.mapIndexed { index, (title, startMs) -> BookChapterEntity(1, index, title, startMs, startMs + 1) }

    private fun file(vararg chapters: Pair<String, Long>) = chapters.map { (title, startMs) -> LocalBookChapter(title, startMs, startMs + 1) }

    private fun starts(known: List<BookChapterEntity>, inFile: List<LocalBookChapter>) = placeInFile(known, inFile)?.map { it.startMs }

    @Test
    fun `advertising before and between the chapters shifts each by its own amount`() {
        val known = feed("Welcome" to 0, "Middle East" to 68_671, "Health" to 1_600_187, "Media" to 2_225_844)
        val inFile = file("Welcome" to 0, "Middle East" to 142_309, "Health" to 1_673_825, "Media" to 2_394_902)

        assertEquals(listOf(0L, 142_309L, 1_673_825L, 2_394_902L), starts(known, inFile))
    }

    @Test
    fun `a chapter the file doesn't have moves along with the one before it`() {
        val known = feed("Welcome" to 0, "Topic" to 100_000, "Correction" to 200_000, "Goodbye" to 300_000)
        val placed = placeInFile(known, file("Welcome" to 0, "Topic" to 170_000, "Goodbye" to 370_000))!!

        assertEquals(listOf(0L, 170_000L, 270_000L, 370_000L), placed.map { it.startMs })
        assertNull(placed[2].inFile)
    }

    @Test
    fun `a chapter with another title in the file is found by its time`() {
        val known = feed("Welcome" to 0, "Topic" to 100_000, "Interview" to 200_000)
        val placed = placeInFile(known, file("Welcome" to 0, "Topic" to 170_000, "Interview with a guest" to 270_500))!!

        assertEquals(270_500L, placed[2].startMs)
        assertEquals("Interview with a guest", placed[2].inFile?.title)
    }

    @Test
    fun `chapters of the same name are matched in order`() {
        val known = feed("Ad" to 0, "Topic" to 60_000, "Ad" to 120_000)

        assertEquals(listOf(10L, 90_000L, 150_000L), starts(known, file("Ad" to 10, "Topic" to 90_000, "Ad" to 150_000)))
    }

    @Test
    fun `a file that describes something else changes nothing`() {
        val known = feed("One" to 0, "Two" to 60_000, "Three" to 120_000)

        assertNull(placeInFile(known, file("Alpha" to 5_000, "Beta" to 30_000)))
        assertNull(placeInFile(known, emptyList()))
        // Fewer than half.
        assertNull(placeInFile(known, file("One" to 0)))
        // The unmatched "Two" would end up behind "Three".
        assertNull(placeInFile(known, file("One" to 90_000, "Three" to 110_000)))
    }

    @Test
    fun `advertising within the current chapter lets something be heard twice rather than missed`() {
        // Chapters end where the next one starts, as the repository stores them.
        fun timed(vararg starts: Long) = starts.toList().zipWithNext().mapIndexed { index, (start, end) -> BookChapterEntity(1, index, "Topic $index", start, end) }
        fun placed(vararg starts: Long) = starts.map { PlacedChapter(it, null) }
        val known = timed(0, 100_000, 300_000, 400_000)

        // 50 s more somewhere in the second chapter: 80 s into it is still 80 s into it, or 130 s.
        assertEquals(180_000L, shiftedPosition(180_000, known, placed(0, 100_000, 350_000), fileEndMs = 450_000))
        // 50 s less: 80 s into it, or only 30 s.
        assertEquals(130_000L, shiftedPosition(180_000, known, placed(0, 100_000, 250_000), fileEndMs = 350_000))
        // Never back into the chapter before.
        assertEquals(100_000L, shiftedPosition(110_000, known, placed(0, 100_000, 250_000), fileEndMs = 350_000))
        // In the last chapter the end of the file counts.
        assertEquals(330_000L, shiftedPosition(380_000, known, placed(0, 100_000, 300_000), fileEndMs = 350_000))
    }
}
