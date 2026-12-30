package de.kleinabersmart.earloft.wear.tile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.ActionBuilders.LaunchAction
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DeviceParametersBuilders.SCREEN_SHAPE_ROUND
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.ProtoLayoutScope
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.playback.EXTRA_OPEN_NOW_PLAYING
import de.kleinabersmart.earloft.wear.EXTRA_OPEN_START
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whole tile is one touch target besides its buttons, on plain black (WO-V2, WO-V13). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlaybackTileLayoutTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val device = DeviceParameters.Builder()
        .setScreenWidthDp(192)
        .setScreenHeightDp(192)
        .setScreenDensity(2f)
        .setScreenShape(SCREEN_SHAPE_ROUND)
        .build()

    /** The root is the layout itself: nothing lies behind it. */
    private fun root(playback: TilePlayback?) =
        playbackTileLayout(context, ProtoLayoutScope(), device, TileContent(playback, SeekSteps.DEFAULT, seedColor = null)) as Column

    private fun Column.opens(): Set<String> =
        (modifiers?.clickable?.onClick as LaunchAction).androidActivity!!.keyToExtraMapping.keys

    @Test
    fun `a tap beside the buttons opens the player`() {
        assertEquals(setOf(EXTRA_OPEN_NOW_PLAYING), root(TilePlayback(title = "Low Orbit", artist = "Orbit & Oak")).opens())
    }

    @Test
    fun `with nothing played yet it opens the start screen`() {
        assertEquals(setOf(EXTRA_OPEN_START), root(null).opens())
    }
}
