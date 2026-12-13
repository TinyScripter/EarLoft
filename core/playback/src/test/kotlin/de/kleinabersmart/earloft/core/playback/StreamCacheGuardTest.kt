package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StreamCacheGuardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var cache: SimpleCache
    private val health = SourceHealth(clock = { 0L })

    @Before
    fun setUp() {
        cache = SimpleCache(tempFolder.newFolder("streams"), NoOpCacheEvictor(), StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext()))
    }

    @After
    fun tearDown() {
        cache.release()
    }

    @Test
    fun `answers of a server api are no audio`() {
        // Subsonic reports a song of another account's library as "not found" with status 200.
        assertFalse(isPlayableContentType("application/json"))
        assertFalse(isPlayableContentType("application/json; charset=utf-8"))
        assertFalse(isPlayableContentType("text/xml;charset=UTF-8"))
        assertFalse(isPlayableContentType("Application/XML"))
    }

    @Test
    fun `audio and unknown types may be audio`() {
        for (type in listOf("audio/flac", "audio/mpeg", "audio/mp4", "application/octet-stream", "video/mp4", "")) {
            assertTrue(type, isPlayableContentType(type))
        }
        assertTrue(isPlayableContentType(null))
    }

    @Test
    fun `the unreadable cached stream of the song is removed, others stay`() {
        val broken = stream("nd:1")
        val fine = stream("nd:2")
        write(broken, """{"subsonic-response":{"status":"failed"}}""")
        write(fine, "fLaC")
        health.rememberOpened(1L, broken)
        health.rememberOpened(2L, fine)

        assertTrue(cache.dropUnreadableStream(1L, health))

        assertTrue(cache.getCachedSpans("nd:1").isEmpty())
        assertEquals(1, cache.getCachedSpans("nd:2").size)
    }

    @Test
    fun `nothing to remove without a cached stream`() {
        health.rememberOpened(1L, stream("nd:1"))
        health.rememberOpened(2L, ResolvedPlayback(PlaybackLocation.LocalFile(Uri.parse("file:///dl/2.flac")), null, sourceId = null))

        // Loading again wouldn't help: the answer came straight from the server or the file.
        assertFalse(cache.dropUnreadableStream(1L, health))
        assertFalse(cache.dropUnreadableStream(2L, health))
        assertFalse(cache.dropUnreadableStream(3L, health))
    }

    private fun stream(key: String) =
        ResolvedPlayback(PlaybackLocation.Remote(Uri.parse("https://music.example/rest/stream?id=$key"), key), null, sourceId = "nd")

    private fun write(playback: ResolvedPlayback, body: String) {
        val bytes = body.toByteArray()
        val location = playback.location as PlaybackLocation.Remote
        val dataSpec = DataSpec.Builder().setUri(location.uri).setKey(location.cacheKey).build()
        CacheWriter(CacheDataSource(cache, ByteArrayDataSource(bytes)), dataSpec, null, null).cache()
    }
}
