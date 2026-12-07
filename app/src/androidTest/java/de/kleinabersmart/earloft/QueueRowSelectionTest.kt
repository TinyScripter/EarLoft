package de.kleinabersmart.earloft

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.ui.spoken.EpisodeSelection
import de.kleinabersmart.earloft.ui.spoken.QueueRow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** TalkBack learns in the queue's multi-selection whether a row is selected, as in the episode lists (review5 P49). */
@RunWith(AndroidJUnit4::class)
class QueueRowSelectionTest {

    @get:Rule
    val rule = createComposeRule()

    private fun episode(id: Long, title: String) = BookWithProgress(
        Book(id = id, serverId = "feed", kind = BookKind.EPISODE, title = title, author = "", durationMs = 60_000, remoteId = "guid-$id"),
        progress = null,
    )

    private fun row(title: String) = rule.onNode(hasText(title))

    @Test
    fun rowsInTheMultiSelectionSayWhetherTheyAreSelected() {
        val selection = EpisodeSelection(listOf(1L))
        rule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(episode(1, "Chosen"), episode(2, "Not chosen")).forEach { item ->
                        QueueRow(
                            item, current = false, withTime = false, inheritedSpeed = 1f, transparent = false,
                            onClick = {}, onRemove = {}, selection = selection,
                        )
                    }
                }
            }
        }

        row("Chosen").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        row("Not chosen").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun withoutASelectionRowsAreNotSelectable() {
        rule.setContent {
            MaterialTheme {
                QueueRow(
                    episode(1, "Plain"), current = false, withTime = false, inheritedSpeed = 1f, transparent = false,
                    onClick = {}, onRemove = {}, selection = EpisodeSelection(emptyList()),
                )
            }
        }

        row("Plain").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    }
}
