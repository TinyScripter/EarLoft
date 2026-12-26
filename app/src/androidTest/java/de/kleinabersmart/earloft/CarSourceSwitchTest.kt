package de.kleinabersmart.earloft

import android.content.ComponentName
import android.content.Context
import android.media.session.PlaybackState
import android.os.Bundle
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A music server switched off in the car ("Music sources", the custom browse action Android Automotive sends; Android Auto on the
 * phone doesn't offer the switches) while its music plays: the titles leave the queue the car shows, also the current one. Needs a
 * music server that is switched on, for the mixed queue also music on the device. Switches the server on again; the queue stays
 * changed.
 */
@RunWith(AndroidJUnit4::class)
class CarSourceSwitchTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private lateinit var browser: MediaBrowser
    /** The legacy connection Android Auto uses. */
    private lateinit var car: android.media.browse.MediaBrowser
    private lateinit var server: String

    @Before
    fun setUp() {
        val service = ComponentName(context.packageName, "de.kleinabersmart.earloft.core.playback.PlaybackService")
        // Only a client that shows switches next to entries gets "Music sources", like Android Automotive.
        browser = onMain {
            MediaBrowser.Builder(context, SessionToken(context, service)).setMaxCommandsForMediaItems(1).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        val connected = CountDownLatch(1)
        val callback = object : android.media.browse.MediaBrowser.ConnectionCallback() {
            override fun onConnected() = connected.countDown()
        }
        car = onMain { android.media.browse.MediaBrowser(context, service, callback, null).apply { connect() } }
        assertTrue("No connection within 10 s", connected.await(10, TimeUnit.SECONDS))
        val sources = children("sources")
        Log.i(TAG, "sources=${sources.map { it.mediaId + "|" + it.mediaMetadata.artist }}")
        val on = sources.firstOrNull { SOURCE_OFF in it.mediaMetadata.supportedCommands }
        assumeTrue("No music server switched on", on != null)
        server = on!!.mediaId
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) switch(SOURCE_ON)
        onMain {
            browser.pause()
            browser.release()
            car.disconnect()
        }
    }

    @Test
    fun onlyTheServersTitles() {
        val (serverAlbums, _) = albums()
        play(songs(serverAlbums.first()).take(5))
        switch(SOURCE_OFF)
        await("empty queue") { it.mediaItemCount == 0 }
        assertEquals(0, carQueueSize())
    }

    @Test
    fun mixedQueueGoesOnWithTheOtherTitles() {
        val (serverAlbums, deviceAlbums) = albums()
        assumeTrue("No music on the device", deviceAlbums.isNotEmpty())
        val onDevice = songs(deviceAlbums.first()).take(3)
        play(songs(serverAlbums.first()).take(5))
        val before = onMain { browser.mediaItemCount }
        onMain { browser.addMediaItems(onDevice) }
        await("titles added") { it.mediaItemCount == before + onDevice.size }

        switch(SOURCE_OFF)
        await("only the device's titles") { it.mediaItemCount == onDevice.size && it.isPlaying }
        assertEquals(onDevice.first().mediaMetadata.title.toString(), onMain { browser.mediaMetadata.title.toString() })
        assertEquals(onDevice.size, carQueueSize())

        onMain { browser.seekToNextMediaItem() }
        await("the next title plays") { it.currentMediaItemIndex == 1 && it.isPlaying }
    }

    /** The albums only the server has and those that stay without it, as the car lists them. */
    private fun albums(): Pair<List<String>, List<String>> {
        val all = children("albums").map { it.mediaId }
        switch(SOURCE_OFF)
        val onDevice = children("albums").map { it.mediaId }
        switch(SOURCE_ON)
        Log.i(TAG, "albums=${all.size} onDevice=${onDevice.size}")
        val fromServer = all - onDevice.toSet()
        assumeTrue("No album only on the server", fromServer.isNotEmpty())
        return fromServer to onDevice
    }

    private fun play(items: List<MediaItem>) {
        onMain {
            browser.shuffleModeEnabled = false
            browser.setMediaItems(items)
            browser.prepare()
            browser.play()
        }
        await("music plays") { it.mediaItemCount == items.size && it.isPlaying }
    }

    private fun switch(action: String) {
        val args = Bundle().apply { putString(MediaConstants.EXTRA_KEY_MEDIA_ID, server) }
        val result = onMain { browser.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }.get(10, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
    }

    private fun children(parent: String): List<MediaItem> =
        onMain { browser.getChildren(parent, 0, Int.MAX_VALUE, null) }.get(20, TimeUnit.SECONDS).value.orEmpty()

    /** The songs of an album, without the entries for playing all of it. */
    private fun songs(album: String): List<MediaItem> = children(album).filter { "song:" in it.mediaId }

    /** The queue of the platform session, which Android Auto shows; no error in its state. */
    private fun carQueueSize(): Int {
        val controller = android.media.session.MediaController(context, car.sessionToken)
        assertTrue("Playback error: ${controller.playbackState}", controller.playbackState?.state != PlaybackState.STATE_ERROR)
        return controller.queue.orEmpty().size
    }

    private fun await(what: String, condition: (Player) -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (onMain { condition(browser) }) return
            Thread.sleep(100)
        }
        val state = onMain { "${browser.mediaItemCount} titles, playing=${browser.isPlaying}, error=${browser.playerError}" }
        throw AssertionError("Not within 15 s: $what ($state)")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val TAG = "CarSourceSwitchTest"
        const val SOURCE_ON = "de.kleinabersmart.earloft.SOURCE_ON"
        const val SOURCE_OFF = "de.kleinabersmart.earloft.SOURCE_OFF"
    }
}
