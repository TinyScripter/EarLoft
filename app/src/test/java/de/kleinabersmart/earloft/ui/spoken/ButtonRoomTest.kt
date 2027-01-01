package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which buttons and labels fit on a narrow screen. */
class ButtonRoomTest {

    private fun inPlayer(width: Int, speed: Int, chapters: Boolean = true) =
        optionalButtonsThatFit(width.dp, fixed = if (chapters) 4 else 3, other = speed.dp, optional = 2)

    @Test
    fun `a common phone shows bookmarks and description in the player`() = assertEquals(2, inPlayer(width = 411 - 48, speed = 58))

    @Test
    fun `on a narrow phone the description of a book with chapters moves to the menu`() {
        assertEquals(1, inPlayer(width = 360 - 48, speed = 58))
        assertEquals(2, inPlayer(width = 360 - 48, speed = 58, chapters = false))
    }

    @Test
    fun `with a very large font the bookmarks move too`() = assertEquals(0, inPlayer(width = 360 - 48, speed = 100))

    @Test
    fun `no more than the optional buttons on a tablet, none without any room`() {
        assertEquals(2, inPlayer(width = 560, speed = 58))
        assertEquals(0, inPlayer(width = 200, speed = 58))
    }

    @Test
    fun `download keeps its share if its label fits into it`() =
        assertEquals(150.dp, downloadButtonWidth(room = 300.dp, playNeeds = 142.dp, downloadNeeds = 146.dp, share = 0.5f))

    @Test
    fun `download takes what its label needs from play`() =
        assertEquals(146.dp, downloadButtonWidth(room = 372.dp, playNeeds = 142.dp, downloadNeeds = 146.dp, share = 0.25f))

    @Test
    fun `play gets what its label needs from the share of the download`() =
        assertEquals(110.dp, downloadButtonWidth(room = 300.dp, playNeeds = 190.dp, downloadNeeds = 100.dp, share = 0.5f))

    @Test
    fun `without room for both labels the download is an icon`() =
        assertNull(downloadButtonWidth(room = 264.dp, playNeeds = 142.dp, downloadNeeds = 146.dp, share = 0.5f))
}
