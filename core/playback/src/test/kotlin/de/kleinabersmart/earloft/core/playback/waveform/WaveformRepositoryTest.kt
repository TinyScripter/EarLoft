package de.kleinabersmart.earloft.core.playback.waveform

import android.media.MediaExtractor
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveformRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private lateinit var cache: SimpleCache
    private var candidates = emptyList<PlaybackLocation>()
    private var decoded = 0
    private var decoder: () -> Waveform? = { Waveform(FloatArray(Waveform.SECTIONS) { 1f }, FloatArray(Waveform.SECTIONS)) }

    private val repository by lazy {
        WaveformRepository(
            RuntimeEnvironment.getApplication(),
            candidatesOf = { candidates.map { ResolvedPlayback(it, null, null) } },
            streamCache = { cache },
            store = WaveformStore({ File(folder.root, "waveforms") }),
            decode = { _: MediaExtractor.() -> Unit ->
                decoded++
                decoder()
            },
        )
    }

    @Before
    fun setUp() {
        cache = SimpleCache(folder.newFolder("streams"), NoOpCacheEvictor(), StandaloneDatabaseProvider(RuntimeEnvironment.getApplication()))
    }

    @After
    fun tearDown() = cache.release()

    @Test
    fun `a stream has a waveform only once it is completely in the cache, and keeps it afterwards`() = runTest {
        candidates = listOf(STREAM)
        assertEquals(listOf(WaveformState.Unavailable), states())

        load(bytes = 1000)
        assertEquals(listOf(WaveformState.Unavailable), states())
        assertEquals(0, decoded)

        load(bytes = null)
        assertLoadedThenReady(states())

        cache.removeResource(STREAM.cacheKey)
        assertTrue(states().single() is WaveformState.Ready)
        assertEquals(1, decoded)
    }

    @Test
    fun `a replaced file is decoded again`() = runTest {
        val file = folder.newFile("song.flac").apply { writeBytes(ByteArray(10)) }
        // The server's stream comes after the download and isn't asked.
        candidates = listOf(PlaybackLocation.LocalFile(Uri.fromFile(file)), STREAM)
        assertLoadedThenReady(states())
        assertTrue(states().single() is WaveformState.Ready)
        assertEquals(1, decoded)

        file.writeBytes(ByteArray(20))
        assertLoadedThenReady(states())
        assertEquals(2, decoded)
    }

    @Test
    fun `a missing or undecodable file ends with the plain bar`() = runTest {
        candidates = listOf(PlaybackLocation.LocalFile(Uri.fromFile(File(folder.root, "gone.flac"))))
        assertEquals(listOf(WaveformState.Unavailable), states())

        val file = folder.newFile("broken.flac").apply { writeBytes(ByteArray(10)) }
        candidates = listOf(PlaybackLocation.LocalFile(Uri.fromFile(file)))
        decoder = { throw IllegalStateException("broken") }
        assertEquals(listOf(WaveformState.Loading, WaveformState.Unavailable), states())
    }

    @Test
    fun `the extractor reads a cached stream at any position and never past what is cached`() {
        load(bytes = null)
        CachedStream(cache, STREAM.uri, STREAM.cacheKey).use { stream ->
            assertEquals(AUDIO.size.toLong(), stream.size)
            for (position in listOf(0, 500, 1000, 200, AUDIO.size - 500)) {
                val buffer = ByteArray(510)
                assertEquals(500, stream.readAt(position.toLong(), buffer, 10, 500))
                assertArrayEquals(AUDIO.copyOfRange(position, position + 500), buffer.copyOfRange(10, 510))
            }
            assertEquals(100, stream.readAt(AUDIO.size - 100L, ByteArray(500), 0, 500))
            assertEquals(-1, stream.readAt(AUDIO.size.toLong(), ByteArray(500), 0, 500))

            cache.removeResource(STREAM.cacheKey)
            assertThrows(IOException::class.java) { stream.readAt(0, ByteArray(500), 0, 500) }
        }
    }

    private suspend fun states(): List<WaveformState> = repository.waveform(1).toList()

    private fun assertLoadedThenReady(states: List<WaveformState>) {
        assertEquals(2, states.size)
        assertEquals(WaveformState.Loading, states[0])
        assertTrue(states[1] is WaveformState.Ready)
    }

    /** As the preloader does it. */
    private fun load(bytes: Long?) {
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory { ByteArrayDataSource(AUDIO) }.createDataSource()
        val spec = DataSpec.Builder().setUri(STREAM.uri).setKey(STREAM.cacheKey).apply { bytes?.let(::setLength) }.build()
        CacheWriter(source, spec, null, null).cache()
    }

    private companion object {
        val STREAM = PlaybackLocation.Remote(Uri.parse("https://music.example/rest/stream?id=1"), "nav:1")
        val AUDIO = ByteArray(3000) { (it * 31 % 251).toByte() }
    }
}
