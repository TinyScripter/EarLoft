package de.kleinabersmart.earloft.wear.tile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.playback.NowPlaying
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** The tile's buttons against a player that reacts like the playback service. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlaybackTileCommandsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dispatcher = StandardTestDispatcher()
    private val store = TilePlaybackStore(context) { "a" }
    private val calls = mutableListOf<String>()
    private val songs = listOf("Low Orbit", "Moss Protocol")

    private lateinit var updater: PlaybackTileUpdater
    private lateinit var player: FakePlayer

    /** Everything the tile doesn't use fails. */
    private inner class FakePlayer(loaded: Boolean = true, connects: Boolean = true) : PlaybackConnection by unused() {
        override val state = MutableStateFlow(PlayerState(current = QueueEntry(songId = 1, title = songs[0], artist = "Orbit & Oak", albumId = 7).takeIf { loaded }))
        override val connected = MutableStateFlow(connects)

        fun report(isPlaying: Boolean, song: Int = 0) {
            state.value = state.value.copy(isPlaying = isPlaying)
            updater.onNowPlayingChanged(NowPlaying(song.toLong(), songs[song], "Orbit & Oak", albumId = 7, isPlaying = isPlaying))
        }

        override fun pause() {
            calls += "pause"
            report(isPlaying = false)
        }

        override fun next() {
            calls += "next"
            report(isPlaying = state.value.isPlaying, song = 1)
        }

        override fun skipForward() {
            calls += "skipForward"
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.commands(player: FakePlayer, start: () -> Unit = { player.report(isPlaying = true) }): PlaybackTileCommands {
        updater = PlaybackTileUpdater(store, backgroundScope) {}
        this@PlaybackTileCommandsTest.player = player
        return PlaybackTileCommands(player, updater, startPlayback = { calls += "start"; start() }, openPlayer = { calls += "open" })
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    @Test
    fun `play starts playback and the tile shows it`() = test {
        commands(FakePlayer()).run(TileCommand.PLAY)
        assertEquals(listOf("start"), calls)
        assertEquals(true, updater.current()?.isPlaying)
    }

    @Test
    fun `play on an outdated tile doesn't touch running playback`() = test {
        val commands = commands(FakePlayer())
        player.report(isPlaying = true)
        commands.run(TileCommand.PLAY)
        assertEquals(emptyList<String>(), calls)
        assertEquals(true, updater.current()?.isPlaying)
    }

    @Test
    fun `without headphones the player opens and the tile says why`() = test {
        val fake = FakePlayer()
        val commands = commands(fake) {
            fake.state.value = fake.state.value.copy(outputSuppressed = true)
            updater.onNowPlayingChanged(NowPlaying(0, songs[0], "Orbit & Oak", albumId = 7, isPlaying = false, waitsForOutput = true))
        }
        fake.report(isPlaying = false)
        commands.run(TileCommand.PLAY)
        assertEquals(listOf("start", "open"), calls)
        assertEquals(true, updater.current()?.needsOutput)
    }

    @Test
    fun `an earlier failure doesn't count for the new start`() = test {
        val fake = FakePlayer()
        fake.state.value = fake.state.value.copy(playFailed = true)
        val commands = commands(fake) {
            fake.state.value = fake.state.value.copy(playFailed = false)
            fake.report(isPlaying = true)
        }
        commands.run(TileCommand.PLAY)
        assertEquals(listOf("start"), calls)
    }

    @Test
    fun `if the system refuses the start the player opens`() = test {
        commands(FakePlayer()) { throw IllegalStateException("not allowed") }.run(TileCommand.PLAY)
        assertEquals(listOf("start", "open"), calls)
    }

    @Test
    fun `with an empty player nothing starts and the tile empties`() = test {
        val commands = commands(FakePlayer(loaded = false))
        updater.onNowPlayingChanged(NowPlaying(1, songs[0], "Orbit & Oak", albumId = 7, isPlaying = false))
        commands.run(TileCommand.PLAY)
        assertEquals(emptyList<String>(), calls)
        assertNull(updater.current())
    }

    @Test
    fun `without a connection the tile keeps its item`() = test {
        val commands = commands(FakePlayer(connects = false))
        updater.onNowPlayingChanged(NowPlaying(1, songs[0], "Orbit & Oak", albumId = 7, isPlaying = false))
        commands.run(TileCommand.PLAY)
        assertEquals(emptyList<String>(), calls)
        assertEquals(songs[0], updater.current()?.title)
    }

    @Test
    fun `pause and next show their outcome`() = test {
        val commands = commands(FakePlayer())
        player.report(isPlaying = true)
        commands.run(TileCommand.NEXT)
        assertEquals(songs[1], updater.current()?.title)
        assertEquals(true, updater.current()?.isPlaying)
        commands.run(TileCommand.PAUSE)
        assertEquals(false, updater.current()?.isPlaying)
        commands.run(TileCommand.SKIP_FORWARD)
        assertEquals(listOf("next", "pause", "skipForward"), calls)
    }

    @Test
    fun `only the buttons' own IDs are commands`() {
        assertEquals(TileCommand.SKIP_BACK, TileCommand.of("skip_back"))
        assertNull(TileCommand.of("open_start"))
        assertNull(TileCommand.of(""))
    }
}

private fun unused(): PlaybackConnection =
    Proxy.newProxyInstance(PlaybackConnection::class.java.classLoader, arrayOf(PlaybackConnection::class.java)) { _, method, _ ->
        error("Not expected: ${method.name}")
    } as PlaybackConnection
