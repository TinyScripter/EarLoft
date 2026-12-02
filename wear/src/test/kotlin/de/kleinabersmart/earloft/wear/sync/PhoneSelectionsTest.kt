package de.kleinabersmart.earloft.wear.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.Wearable
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.wearsync.WearClearScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * While a state from the phone is held, the watch changes nothing on the phone and says why (review6 XN15). Before, removing an
 * album showed "Phone not connected", and "Remove all" or removing a book went out and only took effect once the user decided on
 * the start screen, without a word.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneSelectionsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val guard = RemovalGuard(context) { }
    private val selections = PhoneSelections(
        Wearable.getMessageClient(context),
        PhoneConnection(context, Wearable.getCapabilityClient(context), Wearable.getDataClient(context), Wearable.getNodeClient(context)),
        guard,
    )

    @Test
    fun `every change is refused as held while a state from the phone is held`() = runTest {
        assertEquals(false, guard.allows(drops = true))

        // Without a hold the request would wait for the phone, which never answers here: the timeout turns that into a failure.
        withTimeout(5.seconds) {
            assertEquals(SelectionChange.HELD, selections.setSelected(WearSelectionKind.ALBUM, 10, selected = false))
            assertEquals(SelectionChange.HELD, selections.setSelected(WearSelectionKind.FAVORITES, null, selected = true))
            assertEquals(SelectionChange.HELD, selections.setSpokenSelected(7, selected = true))
            assertEquals(SelectionChange.HELD, selections.deselectSpoken("server", "book"))
            assertEquals(SelectionChange.HELD, selections.clearSelections(WearClearScope.ALL))
        }

        // Nothing was announced as the user's own removal: the hold is still running.
        assertTrue(guard.isHolding())
        assertEquals(false, guard.allows(drops = true))
    }
}
