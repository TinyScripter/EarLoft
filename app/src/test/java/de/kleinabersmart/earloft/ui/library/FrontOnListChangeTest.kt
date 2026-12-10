package de.kleinabersmart.earloft.ui.library

import de.kleinabersmart.earloft.core.model.Album
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a new album list does to the front album of the crate and the carousel (review4 T52, T57, review5 P57). */
class FrontOnListChangeTest {

    private fun album(id: Long) = Album(id = id, title = "Album $id", artist = "Artist", year = null, songCount = 1)

    private fun albums(ids: LongRange) = ids.map(::album)

    @Test
    fun `new albums arriving during a move do not break it off`() {
        // On its way back to the top, at album 30 of 40, a batch of "Recently added" albums arrives at the top.
        val change = frontOnListChange(
            albums(41L..45L) + albums(1L..40L),
            current = 30,
            atStart = false,
            frontId = 31,
            lastResetKey = "added",
            resetKey = "added",
            moving = true,
        )

        assertEquals(FrontOnListChange.Carry(frontId = 26), change)
    }

    @Test
    fun `at rest the front album stays in front of a new list`() {
        val change = frontOnListChange(
            albums(41L..45L) + albums(1L..40L),
            current = 30,
            atStart = false,
            frontId = 31,
            lastResetKey = "added",
            resetKey = "added",
            moving = false,
        )

        assertEquals(FrontOnListChange.JumpTo(index = 35, frontId = 31), change)
    }

    @Test
    fun `a new sort starts at the first album even during a move`() {
        val change = frontOnListChange(
            albums(1L..40L),
            current = 30,
            atStart = false,
            frontId = 31,
            lastResetKey = "title",
            resetKey = "artist",
            moving = true,
        )

        assertEquals(FrontOnListChange.JumpTo(index = 0, frontId = 1), change)
    }

    @Test
    fun `a filter that finished loading is no new filter`() {
        val change = frontOnListChange(
            albums(1L..40L),
            current = 12,
            atStart = false,
            frontId = 13,
            lastResetKey = null,
            resetKey = "rock",
            moving = false,
        )

        assertEquals(FrontOnListChange.JumpTo(index = 12, frontId = 13), change)
    }

    @Test
    fun `a view at the start stays there so new albums at the top show`() {
        val change = frontOnListChange(
            albums(41L..45L) + albums(1L..40L),
            current = 0,
            atStart = true,
            frontId = 1,
            lastResetKey = "added",
            resetKey = "added",
            moving = false,
        )

        assertEquals(FrontOnListChange.JumpTo(index = 0, frontId = 41), change)
    }

    @Test
    fun `a removed front album keeps the position, at most the last album`() {
        val change = frontOnListChange(
            albums(1L..10L),
            current = 25,
            atStart = false,
            frontId = 26,
            lastResetKey = "title",
            resetKey = "title",
            moving = false,
        )

        assertEquals(FrontOnListChange.JumpTo(index = 9, frontId = 10), change)
    }
}
