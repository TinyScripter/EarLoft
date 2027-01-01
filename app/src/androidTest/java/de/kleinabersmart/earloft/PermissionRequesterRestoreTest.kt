package de.kleinabersmart.earloft

import android.app.Instrumentation
import android.content.IntentFilter
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.ui.permission.rememberPermissionRequester
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A permission denied for good sends the user to the app's settings; granted there, the switch that asked turns on on the return.
 * Also when the activity was created anew meanwhile (dark mode, font size changed in the settings, review5 P42).
 */
@RunWith(AndroidJUnit4::class)
class PermissionRequesterRestoreTest {

    @get:Rule
    val rule = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Keeps the system settings from opening over the test; it only counts how often they were asked for. */
    private val settings: Instrumentation.ActivityMonitor = instrumentation.addMonitor(
        IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { addDataScheme("package") },
        Instrumentation.ActivityResult(0, null),
        true,
    )

    /** The system's permission dialog that doesn't show any more: \"Don't allow\" right away. */
    private val deniedForGood = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, false)
            }
        }
    }

    @After
    fun tearDown() {
        instrumentation.removeMonitor(settings)
    }

    @Test
    fun aGrantInTheSettingsCountsAlsoAfterTheActivityWasCreatedAnew() {
        var granted = false
        val results = mutableListOf<Boolean>()
        lateinit var request: () -> Unit
        val tester = StateRestorationTester(rule)
        tester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides deniedForGood) {
                request = rememberPermissionRequester(
                    PERMISSION,
                    deniedTitle = R.string.permission_audio_title,
                    deniedText = R.string.permission_denied_text,
                    isGranted = { granted },
                    onResult = { results += it },
                )
            }
        }

        rule.runOnIdle { request() }
        rule.waitForIdle()
        assertEquals("not without asking", 0, settings.hits)
        assertEquals(listOf(false), results.toList())
        rule.onNodeWithText(instrumentation.targetContext.getString(UiR.string.permission_open_settings)).performClick()
        rule.waitForIdle()
        assertEquals("to the settings", 1, settings.hits)

        // Granted in the settings; meanwhile the activity was created anew.
        granted = true
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        assertEquals(listOf(false, true), results.toList())
    }

    private companion object {
        /** Never asked for by the app, so the system shows no rationale before or after. */
        const val PERMISSION = "android.permission.CAMERA"
    }
}
