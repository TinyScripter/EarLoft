package de.kleinabersmart.earloft.notification

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.settings.NotificationChannelState
import de.kleinabersmart.earloft.ui.settings.readChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class NotificationChannelsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = NotificationManagerCompat.from(context)

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `every channel of the settings page exists afterwards, the problems with sound and everything else silent`() {
        createAllChannels(context)

        AppChannel.entries.forEach { channel ->
            val created = requireNotNull(manager.getNotificationChannelCompat(channel.id)) { channel.id }
            val expected = if (channel == AppChannel.DEVICE_SYNC) {
                NotificationManagerCompat.IMPORTANCE_DEFAULT
            } else {
                NotificationManagerCompat.IMPORTANCE_LOW
            }
            assertEquals(channel.id, expected, created.importance)
            assertEquals(channel.id, context.getString(channel.title), created.name)
        }
    }

    @Test
    fun `from Android 12 the unused watch transfer channel is not created, and one from before goes`() {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(AppChannel.WATCH_TRANSFER.id, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("before").build(),
        )

        createAllChannels(context)

        assertNull(manager.getNotificationChannelCompat(AppChannel.WATCH_TRANSFER.id))
        (AppChannel.entries - AppChannel.WATCH_TRANSFER).forEach { assertNotNull(it.id, manager.getNotificationChannelCompat(it.id)) }
    }

    @Test
    fun `the page shows how the user set each channel in the Android settings`() {
        createAllChannels(context)
        // New episodes as the user set them in the Android settings ("Default" with pop-up). Robolectric hands out the stored
        // channel; it doesn't model that Android keeps a channel the user changed when the app creates it again.
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(AppChannel.NEW_EPISODES.id).importance =
            NotificationManager.IMPORTANCE_HIGH

        val state = readChannels(context, listOf(AppChannel.NEW_MUSIC, AppChannel.NEW_EPISODES, AppChannel.DEVICE_SYNC))

        assertTrue(state.appEnabled)
        assertEquals(
            listOf(ChannelLevel.SILENT, ChannelLevel.POP_UP, ChannelLevel.SOUND),
            state.channels!!.map { it.level },
        )
    }

    @Test
    fun `notifications switched off for the whole app are reported`() {
        createAllChannels(context)
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)

        assertFalse(readChannels(context, AppChannel.entries).appEnabled)
    }

    @Test
    fun `a channel that is missing is left out instead of showing a wrong state`() {
        val state = readChannels(context, listOf(AppChannel.NEW_BOOKS))

        assertEquals(emptyList<NotificationChannelState>(), state.channels)
    }

    @Test
    fun `hidden areas take their notifications along, the watch transfer only shows where it is used`() {
        val podcastsOnly = shownChannels(listOf(SpokenMode.PODCASTS), watchTransferUsed = false)

        assertEquals(listOf(AppChannel.NEW_EPISODES, AppChannel.DEVICE_SYNC, AppChannel.DOWNLOADS), podcastsOnly)
        assertEquals(AppChannel.entries, shownChannels(SpokenMode.entries, watchTransferUsed = true))
    }

    @Test
    fun `long scans stay on the page with only audiobooks shown, since audiobook shares are scanned too`() {
        val booksOnly = shownChannels(listOf(SpokenMode.BOOKS), watchTransferUsed = false)

        assertEquals(
            listOf(AppChannel.NEW_BOOKS, AppChannel.DEVICE_SYNC, AppChannel.DOWNLOADS, AppChannel.LIBRARY_SCAN),
            booksOnly,
        )
    }

    @Test
    fun `every importance maps to a level`() {
        assertEquals(ChannelLevel.OFF, channelLevel(NotificationManagerCompat.IMPORTANCE_NONE))
        assertEquals(ChannelLevel.MINIMIZED, channelLevel(NotificationManagerCompat.IMPORTANCE_MIN))
        assertEquals(ChannelLevel.SILENT, channelLevel(NotificationManagerCompat.IMPORTANCE_LOW))
        assertEquals(ChannelLevel.SOUND, channelLevel(NotificationManagerCompat.IMPORTANCE_DEFAULT))
        assertEquals(ChannelLevel.POP_UP, channelLevel(NotificationManagerCompat.IMPORTANCE_HIGH))
        assertEquals(ChannelLevel.POP_UP, channelLevel(NotificationManagerCompat.IMPORTANCE_MAX))
    }

    @Test
    fun `channel ids are unique`() {
        assertEquals(AppChannel.entries.size, AppChannel.entries.map { it.id }.toSet().size)
    }
}
