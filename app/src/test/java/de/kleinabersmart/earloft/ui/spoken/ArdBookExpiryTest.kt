package de.kleinabersmart.earloft.ui.spoken

import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the confirmation to delete a download warns that the book can't be streamed again (review6 X13). */
class ArdBookExpiryTest {

    private fun book(serverId: String, availableUntil: Long?) = Book(
        id = 1, serverId = serverId, kind = BookKind.BOOK, title = "Book", author = "Author", durationMs = 1_000,
        remoteId = "r1", availableUntil = availableUntil,
    )

    @Test
    fun `a book from ARD Sounds whose availability has ended is gone`() {
        assertTrue(book(ARD_BOOK_SERVER_ID, availableUntil = 1_000).isGoneFromArdSounds(now = 2_000))
        assertTrue(book(ARD_BOOK_SERVER_ID, availableUntil = 2_000).isGoneFromArdSounds(now = 2_000))
    }

    @Test
    fun `a book that is still available, without a limit or from another source is not`() {
        assertFalse(book(ARD_BOOK_SERVER_ID, availableUntil = 3_000).isGoneFromArdSounds(now = 2_000))
        assertFalse(book(ARD_BOOK_SERVER_ID, availableUntil = null).isGoneFromArdSounds(now = 2_000))
        assertFalse(book("abs", availableUntil = 1_000).isGoneFromArdSounds(now = 2_000))
    }
}
