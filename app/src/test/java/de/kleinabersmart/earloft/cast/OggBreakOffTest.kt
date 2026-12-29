package de.kleinabersmart.earloft.cast

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.cast.MediaError
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.CastMediaResolver
import de.kleinabersmart.earloft.core.data.repository.PhoneCastServer
import de.kleinabersmart.earloft.core.data.source.MusicDataSources
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.ExternalPlayback
import de.kleinabersmart.earloft.core.datasource.ExternalStream
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** A receiver whose model isn't known to break off Ogg files does it anyway. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class OggBreakOffTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var db: EarLoftDatabase
    @Inject lateinit var audiobookshelf: AudiobookshelfServers

    private lateinit var models: OggBreakOffModels
    private lateinit var cache: CastMediaCache
    private var albumId = 0L

    @Before
    fun setUp() = runBlocking {
        hilt.inject()
        models = OggBreakOffModels(ApplicationProvider.getApplicationContext())
        cache = CastMediaCache(CastMediaResolver(db.libraryDao(), db.downloadDao(), Sources, Phone), audiobookshelf, Phone, models)
        db.sourceDao().upsert(SourceEntity("local", SourceType.LOCAL, "local"))
        db.sourceDao().upsert(SourceEntity("nd", SourceType.SUBSONIC, "nd"))
        albumId = db.mergeDao().insertAlbum(
            AlbumEntity(title = "A", sortTitle = "A", normTitle = "a", albumArtistDisplay = "B", normAlbumArtist = "b"),
        )
    }

    @Test
    fun `after a break-off servers transcode Ogg, everything else stays`() = runBlocking {
        val opus = song("nd", "1", "audio/opus")
        val flac = song("nd", "2", "audio/flac")
        val onPhone = song("local", "3", "audio/ogg")
        cache.startSession("Some Speaker")
        cache.prepare(listOf(opus, flac, onPhone))
        assertEquals("audio/opus", cache.get(opus)?.mimeType)

        assertTrue(cache.avoidOgg())
        cache.prepare(listOf(opus, flac, onPhone))

        assertEquals("audio/mpeg", cache.get(opus)?.mimeType)
        assertEquals("http://nd/1?mp3", cache.get(opus)?.streamUrl)
        assertEquals("http://nd/2", cache.get(flac)?.streamUrl)
        assertEquals("audio/ogg", cache.get(onPhone)?.mimeType)
    }

    @Test
    fun `a model that broke off once gets Ogg transcoded from the start of the next session`() = runBlocking {
        val opus = song("nd", "1", "audio/opus")
        cache.startSession("Some Speaker")
        assertTrue(cache.avoidOgg())
        assertFalse(cache.avoidOgg())

        cache.startSession("Another Speaker")
        cache.prepare(listOf(opus))
        assertEquals("audio/opus", cache.get(opus)?.mimeType)

        cache.startSession("some speaker ")
        cache.prepare(listOf(opus))
        assertEquals("audio/mpeg", cache.get(opus)?.mimeType)
        assertFalse(cache.avoidOgg())

        // Known without ever having broken off here.
        cache.startSession("Google Home")
        assertFalse(cache.avoidOgg())
        assertFalse(models.contains("Google Home"))
    }

    @Test
    fun `a remembered model is tried with Ogg again after 90 days`() {
        val start = 1_800_000_000_000L
        models.remember("Some Speaker", start)

        assertTrue(models.contains("Some Speaker", start + OggBreakOffModels.KEEP_MS - 1))
        // The clock went back behind the entry, or the time is up.
        assertFalse(models.contains("Some Speaker", start + OggBreakOffModels.KEEP_MS))
        models.remember("Some Speaker", start)
        assertFalse(models.contains("Some Speaker", start - 1))

        models.remember(null, start)
        assertFalse(models.contains(null, start))
    }

    @Test
    fun `only a decoding error of an Ogg file is a break-off`() {
        assertTrue(isOggBreakOff(MediaError.DetailedErrorCode.MEDIA_DECODE, "audio/ogg"))
        assertTrue(isOggBreakOff(MediaError.DetailedErrorCode.MEDIA_DECODE, "audio/Opus"))
        assertFalse(isOggBreakOff(MediaError.DetailedErrorCode.MEDIA_DECODE, "audio/mpeg"))
        assertFalse(isOggBreakOff(MediaError.DetailedErrorCode.MEDIA_NETWORK, "audio/ogg"))
        assertFalse(isOggBreakOff(null, "audio/ogg"))
        assertFalse(isOggBreakOff(MediaError.DetailedErrorCode.MEDIA_DECODE, null))
    }

    private suspend fun song(sourceId: String, remoteId: String, mimeType: String): Long {
        val songId = db.mergeDao().insertSong(
            SongEntity(albumId = albumId, title = "S", normTitle = "s", artistDisplay = "B", durationMs = 1, dateAdded = 0),
        )
        db.mergeDao().insertSongSource(
            SongSourceEntity(
                uid = "$sourceId:$remoteId", songId = songId, sourceId = sourceId, remoteId = remoteId,
                mimeType = mimeType, seenInGeneration = 1,
            ),
        )
        return songId
    }

    private object Phone : PhoneCastServer {
        override fun fileUrl(uri: Uri, mimeType: String) = "phone:$uri"
        override fun relayUrl(url: Uri, mimeType: String) = null
        override fun albumCoverUrl(albumId: Long) = null
        override fun bookCoverUrl(bookId: Long) = null
    }

    private object Sources : MusicDataSources {
        private open class Source(override val sourceId: String, override val type: SourceType) : MusicDataSource {
            override val displayName = sourceId
            override fun fullScan(): Flow<SourceBatch> = emptyFlow()
            override suspend fun resolvePlayback(remoteId: String): PlaybackLocation =
                PlaybackLocation.LocalFile(Uri.parse("content://media/$remoteId"))
            override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
        }

        private class Server : Source("nd", SourceType.SUBSONIC), ExternalPlayback {
            override fun externalStreamUrl(remoteId: String) = "http://nd/$remoteId"
            override fun externalMp3Stream(remoteId: String, maxKbps: Int) = ExternalStream("http://nd/$remoteId?mp3", "audio/mpeg")
            override fun externalCoverUrl(coverRemoteId: String, sizePx: Int) = "http://nd/cover/$coverRemoteId"
        }

        private val all = listOf(Source("local", SourceType.LOCAL), Server())

        override suspend fun all() = all
        override suspend fun get(sourceId: String) = all.firstOrNull { it.sourceId == sourceId }
    }
}
