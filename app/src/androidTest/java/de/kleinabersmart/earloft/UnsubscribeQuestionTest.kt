package de.kleinabersmart.earloft

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kleinabersmart.earloft.core.data.spoken.ArdSubscription
import de.kleinabersmart.earloft.ui.spoken.UnsubscribeQuestion
import de.kleinabersmart.earloft.ui.spoken.rememberUnsubscribeQuestion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The question "End ARD subscription?" in "My series" (review5 P51, 8.12). */
@RunWith(AndroidJUnit4::class)
class UnsubscribeQuestionTest {

    @get:Rule
    val rule = createComposeRule()

    private val show = ArdSubscription("show-1", "Crime night")
    private var subscriptions by mutableStateOf(listOf(show))
    private lateinit var question: UnsubscribeQuestion

    /** Compositions so far: the one after a rotation is the second. */
    private var compositions = 0

    /** After a rotation the subscriptions are still loading until this is set. */
    private var loadedAgain by mutableStateOf(false)

    private fun StateRestorationTester.showQuestion() = setContent {
        val composition = androidx.compose.runtime.remember { ++compositions }
        question = rememberUnsubscribeQuestion(if (composition > 1 && !loadedAgain) emptyList() else subscriptions)
        Text("Asked: ${question.subscription?.title ?: "nothing"}")
    }

    @Test
    fun theQuestionStaysWhenTheScreenIsRotated() {
        loadedAgain = true
        val tester = StateRestorationTester(rule)
        tester.showQuestion()
        rule.runOnIdle { question.ask("show-1") }
        rule.onNodeWithText("Asked: Crime night").assertExists()

        tester.emulateSavedInstanceStateRestore()

        rule.onNodeWithText("Asked: Crime night").assertExists()
    }

    @Test
    fun theQuestionWaitsForTheSubscriptionsStillLoadingAfterARotation() {
        val tester = StateRestorationTester(rule)
        tester.showQuestion()
        rule.runOnIdle { question.ask("show-1") }
        rule.waitForIdle()

        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Asked: nothing").assertExists()
        loadedAgain = true

        rule.onNodeWithText("Asked: Crime night").assertExists()
    }

    @Test
    fun aSubscriptionEndedElsewhereEndsTheQuestionForGood() {
        loadedAgain = true
        val tester = StateRestorationTester(rule)
        tester.showQuestion()
        rule.runOnIdle { question.ask("show-1") }
        rule.waitForIdle()

        subscriptions = emptyList()
        rule.waitForIdle()
        subscriptions = listOf(show)

        rule.onNodeWithText("Asked: nothing").assertExists()
    }
}
