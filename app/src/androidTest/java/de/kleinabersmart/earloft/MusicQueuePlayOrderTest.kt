package de.kleinabersmart.earloft

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.ui.player.QueueList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** With shuffle the music queue lists its titles in playback order and acts on the titles, not on their rows. */
@RunWith(AndroidJUnit4::class)
class MusicQueuePlayOrderTest {

    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val queue = List(5) { QueueEntry(songId = it.toLong(), title = "Song $it", artist = "Band", albumId = null) }

    /** Song 2 plays; song 4 played before it; songs 0, 3 and 1 follow in that order. */
    private val shuffled = PlayerState(
        current = queue[2], queue = queue, currentIndex = 2, shuffle = true, earlierIndices = listOf(4), laterIndices = listOf(0, 3, 1),
    )

    private val clicks = mutableListOf<Int>()
    private val removals = mutableListOf<Int>()
    private val moves = mutableListOf<Pair<Int, Int>>()
    private val playOrderMoves = mutableListOf<Pair<Int, Int>>()

    private fun show(initial: PlayerState): (PlayerState) -> Unit {
        var state by mutableStateOf(initial)
        rule.setContent {
            MaterialTheme {
                QueueList(
                    state = state,
                    onItemClick = { clicks += it },
                    onRemove = { removals += it },
                    onMove = { from, to -> moves += from to to },
                    onMoveInPlayOrder = { index, target -> playOrderMoves += index to target },
                    endlessMix = false,
                    onEndlessMixChange = {},
                )
            }
        }
        return { state = it }
    }

    /** The row of [title] (the list item merges its texts with the click). */
    private fun row(title: String) = rule.onNode(hasText(title).and(hasClickAction()))

    /** The titles from top to bottom, as the list places them. */
    private fun shownTitles(): List<String> {
        rule.waitForIdle()
        return queue.map { it.title }.sortedBy { row(it).fetchSemanticsNode().boundsInRoot.top }
    }

    private fun moveUp(title: String) {
        val up = context.getString(R.string.action_move_up)
        val action = row(title).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == up }
        rule.runOnIdle { action.action() }
        rule.waitForIdle()
    }

    @Test
    fun withShuffleTheTitlesStandInPlaybackOrder() {
        show(shuffled)

        assertEquals(listOf("Song 4", "Song 2", "Song 0", "Song 3", "Song 1"), shownTitles())
    }

    @Test
    fun withoutShuffleOrWhileCastingTheTitlesStandInListOrder() {
        val update = show(shuffled.copy(shuffle = false))
        assertEquals(listOf("Song 0", "Song 1", "Song 2", "Song 3", "Song 4"), shownTitles())

        update(shuffled.copy(isRemote = true))
        assertEquals(listOf("Song 0", "Song 1", "Song 2", "Song 3", "Song 4"), shownTitles())
    }

    @Test
    fun aTapAndTheRemoveButtonUseTheTitlesIndexInTheQueue() {
        show(shuffled)

        // Song 3 is the fourth row, but the title at index 3 of the queue.
        row("Song 3").performClick()
        rule.onNode(
            hasContentDescription(context.getString(R.string.action_remove_from_queue)).and(hasAnyAncestor(hasText("Song 0"))),
        ).performClick()

        assertEquals(listOf(3), clicks)
        assertEquals(listOf(0), removals)
    }

    @Test
    fun movingWithShuffleChangesThePlaybackOrderByTitle() {
        show(shuffled)

        // Song 1 (last row) one up, to the place of song 3.
        moveUp("Song 1")

        assertEquals(listOf(1 to 3), playOrderMoves)
        assertEquals(emptyList<Pair<Int, Int>>(), moves)
        assertEquals(listOf("Song 4", "Song 2", "Song 0", "Song 1", "Song 3"), shownTitles())
    }

    @Test
    fun movingWithoutShuffleMovesInTheList() {
        show(shuffled.copy(shuffle = false))

        moveUp("Song 1")

        assertEquals(listOf(1 to 0), moves)
        assertEquals(emptyList<Pair<Int, Int>>(), playOrderMoves)
    }

    @Test
    fun aNewPlaybackOrderFromTheSessionReordersTheRows() {
        val update = show(shuffled)

        // The session moved song 1 in front of song 0 (from another controller, e.g. after a drag that was answered).
        update(shuffled.copy(laterIndices = listOf(1, 0, 3)))

        assertEquals(listOf("Song 4", "Song 2", "Song 1", "Song 0", "Song 3"), shownTitles())
    }
}
