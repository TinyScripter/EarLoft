package de.kleinabersmart.earloft.wear.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.wear.compose.material3.MaterialTheme
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Touch areas and title lines of the whole now playing view, at density 2 on a 227 dp watch and a 192 dp one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w227dp-h227dp-round-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private var tapped: String? = null
    private var seekedTo: Long? = null

    private fun show(spoken: Boolean = false, fontScale: Float = 1f, title: String = TITLE, artist: String = ARTIST) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(2f, fontScale)) {
            MaterialTheme {
                NowPlayingContent(
                    state = if (spoken) {
                        PlayerState(spoken = SpokenEntry(1, 0, title, artist), durationMs = 200_000)
                    } else {
                        PlayerState(current = QueueEntry(1, title, artist, 1), durationMs = 200_000)
                    },
                    positionMs = { 80_000 },
                    cover = null,
                    volume = 0.4f,
                    volumeVisible = false,
                    sleepTimerAvailable = true,
                    sleepTimerRemainingMs = null,
                    onSleepTimer = { tapped = "sleep" },
                    chapterTitle = CHAPTER.takeIf { spoken },
                    chaptersAvailable = spoken,
                    onChapters = { tapped = "chapters" },
                    bookmarksAvailable = spoken,
                    onBookmark = { tapped = "bookmark" },
                    onPrevious = { tapped = "previous" },
                    onPlayPause = { tapped = "play" },
                    onNext = { tapped = "next" },
                    onSkipBack = {},
                    onSkipForward = {},
                    onShuffle = { tapped = "shuffle" },
                    onRepeat = { tapped = "repeat" },
                    onOutput = {},
                    onCrown = {},
                    onSeek = { seekedTo = it },
                    pageIndicator = true,
                )
            }
        }
    }

    /** Taps at a point in dp relative to the screen center and tells which button reacted. */
    private fun tapAt(x: Float, y: Float): String? {
        tapped = null
        compose.onRoot().performTouchInput { click(center + Offset(x, y) * 2f) }
        compose.waitForIdle()
        return tapped
    }

    /** The lines that are really shown; the others exist but are not placed. */
    private fun lines() = listOf(CHAPTER, TITLE, ARTIST).filter { text ->
        compose.onAllNodesWithText(text).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }
    }

    @Test
    fun `the small buttons also react just outside their drawn shape`() {
        show()
        // Drawn up to 17 dp above and below their centers, at about 63 dp (outer) and 73 dp (middle) below the screen center.
        assertEquals("shuffle", tapAt(-48f, 63f - 21f))
        assertEquals("repeat", tapAt(0f, 73f - 21f))
        assertEquals("sleep", tapAt(48f, 63f - 21f))
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-xhdpi")
    fun `on a small watch the small buttons also react just outside their drawn shape`() {
        show()
        assertEquals("shuffle", tapAt(-48f, 52f - 19f))
        assertEquals("repeat", tapAt(0f, 62f - 19f))
        assertEquals("sleep", tapAt(48f, 52f - 19f))
    }

    @Test
    fun `the main controls react`() {
        show()
        assertEquals("previous", tapAt(-64f, 0f))
        assertEquals("play", tapAt(0f, 0f))
        assertEquals("next", tapAt(64f, 0f))
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-xhdpi")
    fun `a drag along the ring that starts right beside a small button seeks`() {
        show()
        compose.onRoot().performTouchInput { swipe(center + Offset(65f, 65f) * 2f, center + Offset(90f, 14f) * 2f, 500) }
        compose.waitForIdle()
        assertNotNull(seekedTo)
        assertNull(tapped)
    }

    @Test
    fun `a movement in the inner area does not seek`() {
        show()
        compose.onRoot().performTouchInput { swipe(center + Offset(0f, 45f) * 2f, center + Offset(-60f, 40f) * 2f, 500) }
        compose.waitForIdle()
        assertNull(seekedTo)
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-xhdpi")
    fun `on a small watch title and artist stay up to font size 1_12`() {
        show(fontScale = 1.12f)
        assertEquals(listOf(TITLE, ARTIST), lines())
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-xhdpi")
    fun `on a small watch the chapter stays up to font size 1_06`() {
        show(spoken = true, fontScale = 1.06f)
        assertEquals(listOf(CHAPTER, TITLE), lines())
    }

    @Test
    fun `on a large watch all three lines of a book stay up to font size 1_12`() {
        show(spoken = true, fontScale = 1.12f)
        assertEquals(listOf(CHAPTER, TITLE, ARTIST), lines())
    }

    @Test
    fun `a song without title and artist does not crash the view`() {
        show(title = "", artist = "")
        assertEquals("play", tapAt(0f, 0f))
    }

    private companion object {
        const val CHAPTER = "Chapter"
        const val TITLE = "Title"
        const val ARTIST = "Artist"
    }
}
