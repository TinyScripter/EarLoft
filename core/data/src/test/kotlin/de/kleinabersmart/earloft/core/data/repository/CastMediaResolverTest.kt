package de.kleinabersmart.earloft.core.data.repository

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.source.MusicDataSources
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.ExternalPlayback
import de.kleinabersmart.earloft.core.datasource.ExternalStream
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.model.DownloadState
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CastMediaResolverTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var resolver: CastMediaResolver
    private var albumId = 0L
    private val phone = FakePhone()

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        resolver = CastMediaResolver(db.libraryDao(), db.downloadDao(), Sources, phone)
        db.sourceDao().upsert(SourceEntity("local", SourceType.LOCAL, "local"))
        db.sourceDao().upsert(SourceEntity("nd", SourceType.SUBSONIC, "nd", priority = 0))
        db.sourceDao().upsert(SourceEntity("nd2", SourceType.SUBSONIC, "nd2", priority = 5))
        db.sourceDao().upsert(SourceEntity("dav", SourceType.WEBDAV, "dav"))
        albumId = db.mergeDao().insertAlbum(AlbumEntity(title = "A", sortTitle = "A", normTitle = "a", albumArtistDisplay = "B", normAlbumArtist = "b"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `local-only songs come from the phone, local copies of server songs stream from the server`() = runTest {
        val localOnly = song("local" to "9")
        val both = song("local" to "8", "nd" to "1")

        val media = resolver.resolve(listOf(localOnly, both))

        assertEquals("phone:content://media/9 audio/mpeg", media[localOnly]?.streamUrl)
        assertEquals("phone-cover:$albumId", media[localOnly]?.coverUrl)
        assertEquals(PhoneCastServer.SOURCE_ID, media[localOnly]?.sourceId)
        assertTrue(media[localOnly]!!.viaPhone)
        assertEquals("http://nd/stream/1", media[both]?.streamUrl)
        assertEquals("http://nd/cover/1", media[both]?.coverUrl)
        // The receiver loads from the server itself: a VPN on the phone is not in its way.
        assertFalse(media[both]!!.viaPhone)
    }

    @Test
    fun `without an address on the network the phone serves nothing`() = runTest {
        val localOnly = song("local" to "9")
        phone.online = false

        assertNull(resolver.resolve(listOf(localOnly))[localOnly])
    }

    @Test
    fun `local files the receiver cannot play are left out`() = runTest {
        val wma = song("local" to "9", mimeType = "audio/x-ms-wma")

        assertNull(resolver.resolve(listOf(wma))[wma])
    }

    @Test
    fun `a download plays from the phone when the receiver cannot reach its server`() = runTest {
        val songId = song("nd" to "1", mimeType = "audio/flac")
        val file = File.createTempFile("download", ".mp3").apply { deleteOnExit() }
        db.downloadDao().insertIfAbsent(listOf(DownloadEntity(sourceUid = "nd:1", songId = songId, state = DownloadState.DONE, filePath = file.path)))

        assertEquals("http://nd/stream/1", resolver.resolve(listOf(songId))[songId]?.streamUrl)
        val fromPhone = resolver.resolve(listOf(songId), excludedSources = setOf("nd"))[songId]
        assertEquals("phone:${Uri.fromFile(file)} audio/mpeg", fromPhone?.streamUrl)
        assertEquals("audio/mpeg", fromPhone?.mimeType)
        assertNull(resolver.resolve(listOf(songId), excludedSources = setOf("nd", PhoneCastServer.SOURCE_ID))[songId])
    }

    @Test
    fun `server priority decides between servers`() = runTest {
        val songId = song("nd" to "1", "nd2" to "2")

        assertEquals("http://nd2/stream/2", resolver.resolve(listOf(songId))[songId]?.streamUrl)
    }

    @Test
    fun `a server the receiver could not reach is skipped`() = runTest {
        val both = song("nd" to "1", "nd2" to "2")
        val onlyExcluded = song("nd2" to "3")

        val media = resolver.resolve(listOf(both, onlyExcluded), excludedSources = setOf("nd2"))

        assertEquals("http://nd/stream/1", media[both]?.streamUrl)
        assertEquals("nd", media[both]?.sourceId)
        assertNull(media[onlyExcluded])
    }

    @Test
    fun `unsupported or unknown formats are transcoded to mp3`() = runTest {
        val flac = song("nd" to "1", mimeType = "audio/flac")
        val wma = song("nd" to "2", mimeType = "audio/x-ms-wma")
        val unknown = song("nd" to "3", mimeType = null)

        val media = resolver.resolve(listOf(flac, wma, unknown))

        assertEquals("audio/flac", media[flac]?.mimeType)
        assertEquals("http://nd/stream/1", media[flac]?.streamUrl)
        assertEquals("audio/mpeg", media[wma]?.mimeType)
        assertEquals("http://nd/stream/2?format=mp3&maxBitRate=320", media[wma]?.streamUrl)
        assertEquals("http://nd/stream/3?format=mp3&maxBitRate=320", media[unknown]?.streamUrl)
    }

    @Test
    fun `for a receiver that breaks off Ogg files the server transcodes them, and only them`() = runTest {
        val opus = song("nd" to "1", mimeType = "audio/ogg")
        val named = song("nd" to "2", mimeType = "audio/opus")
        val mp3 = song("nd" to "3")
        val onPhone = song("local" to "9", mimeType = "audio/ogg")

        assertEquals("http://nd/stream/1", resolver.resolve(listOf(opus))[opus]?.streamUrl)
        val media = resolver.resolve(listOf(opus, named, mp3, onPhone), transcodeOgg = true)

        assertEquals("http://nd/stream/1?format=mp3&maxBitRate=320", media[opus]?.streamUrl)
        assertEquals("audio/mpeg", media[opus]?.mimeType)
        assertEquals("http://nd/stream/2?format=mp3&maxBitRate=320", media[named]?.streamUrl)
        assertEquals("http://nd/stream/3", media[mp3]?.streamUrl)
        // The phone can't transcode: better without the last seconds than not at all.
        assertEquals("phone:content://media/9 audio/ogg", media[onPhone]?.streamUrl)
    }

    @Test
    fun `a converted song has the type its server delivers it in`() = runTest {
        val wma = song("nd2" to "1", mimeType = "audio/x-ms-wma")

        assertEquals(HLS, resolver.resolve(listOf(wma))[wma]?.mimeType)
    }

    @Test
    fun `a converted song knows its original if the receiver can play it`() = runTest {
        val opus = song("nd" to "1", mimeType = "audio/opus")
        val wma = song("nd" to "2", mimeType = "audio/x-ms-wma")
        val mp3 = song("nd" to "3")

        val media = resolver.resolve(listOf(opus, wma, mp3), transcodeOgg = true)

        val original = media[opus]?.asOriginal()
        assertEquals("http://nd/stream/1", original?.streamUrl)
        assertEquals("audio/opus", original?.mimeType)
        assertEquals("http://nd/cover/1", original?.coverUrl)
        assertEquals("nd", original?.sourceId)
        assertNull(original?.conversion)
        assertNotNull(media[wma]?.conversion)
        assertNull(media[wma]?.asOriginal())
        assertNull(media[mp3]?.conversion)
    }

    @Test
    fun `a share's song is relayed by the phone under the share`() = runTest {
        val songId = song("dav" to "Album/1.flac", mimeType = "audio/flac")

        val media = resolver.resolve(listOf(songId))[songId]

        assertEquals("relay:http://dav/Album/1.flac audio/flac", media?.streamUrl)
        assertEquals("audio/flac", media?.mimeType)
        assertEquals("phone-cover:$albumId", media?.coverUrl)
        // A share the phone can't reach is excluded on its own, not with the phone's files.
        assertEquals("dav", media?.sourceId)
        // But the receiver loads from the phone, so a VPN there can block it (the hint on a failed load).
        assertTrue(media!!.viaPhone)
    }

    @Test
    fun `an excluded share is no longer relayed, while the phone's files still are`() = runTest {
        val relayed = song("dav" to "1.mp3")
        val downloaded = song("dav" to "2.mp3")
        val file = File.createTempFile("download", ".mp3").apply { deleteOnExit() }
        db.downloadDao().insertIfAbsent(listOf(DownloadEntity(sourceUid = "dav:2.mp3", songId = downloaded, state = DownloadState.DONE, filePath = file.path)))

        val media = resolver.resolve(listOf(relayed, downloaded), excludedSources = setOf("dav"))

        assertNull(media[relayed])
        assertEquals(PhoneCastServer.SOURCE_ID, media[downloaded]?.sourceId)
    }

    @Test
    fun `a server the receiver loads from itself comes before the relay, and so does a download`() = runTest {
        val alsoOnServer = song("dav" to "1.mp3", "nd" to "1")
        val downloaded = song("dav" to "2.mp3")
        val file = File.createTempFile("download", ".mp3").apply { deleteOnExit() }
        db.downloadDao().insertIfAbsent(listOf(DownloadEntity(sourceUid = "dav:2.mp3", songId = downloaded, state = DownloadState.DONE, filePath = file.path)))

        val media = resolver.resolve(listOf(alsoOnServer, downloaded))

        assertEquals("http://nd/stream/1", media[alsoOnServer]?.streamUrl)
        assertEquals("phone:${Uri.fromFile(file)} audio/mpeg", media[downloaded]?.streamUrl)
    }

    @Test
    fun `no relay without the phone or for a format the receiver cannot play`() = runTest {
        val mp3 = song("dav" to "1.mp3")
        val wma = song("dav" to "2.wma", mimeType = "audio/x-ms-wma")

        assertNull(resolver.resolve(listOf(wma))[wma])
        assertNull(resolver.resolve(listOf(mp3), excludedSources = setOf(PhoneCastServer.SOURCE_ID))[mp3])
        phone.online = false
        assertNull(resolver.resolve(listOf(mp3))[mp3])
    }

    private suspend fun song(vararg sources: Pair<String, String>, mimeType: String? = "audio/mpeg"): Long {
        val songId = db.mergeDao().insertSong(
            SongEntity(albumId = albumId, title = "S", normTitle = "s", artistDisplay = "B", durationMs = 1, dateAdded = 0),
        )
        sources.forEach { (sourceId, remoteId) ->
            db.mergeDao().insertSongSource(
                SongSourceEntity(
                    uid = "$sourceId:$remoteId", songId = songId, sourceId = sourceId, remoteId = remoteId,
                    mimeType = mimeType, seenInGeneration = 1,
                ),
            )
        }
        return songId
    }

    private class FakePhone : PhoneCastServer {
        var online = true
        override fun fileUrl(uri: Uri, mimeType: String) = if (online) "phone:$uri $mimeType" else null
        override fun relayUrl(url: Uri, mimeType: String) = if (online) "relay:$url $mimeType" else null
        override fun albumCoverUrl(albumId: Long) = if (online) "phone-cover:$albumId" else null
        override fun bookCoverUrl(bookId: Long) = null
    }

    private companion object {
        const val HLS = "application/vnd.apple.mpegurl"
    }

    private object Sources : MusicDataSources {
        private fun local() = object : MusicDataSource {
            override val sourceId = "local"
            override val type = SourceType.LOCAL
            override val displayName = "local"
            override fun fullScan(): Flow<SourceBatch> = emptyFlow()
            override suspend fun resolvePlayback(remoteId: String) = PlaybackLocation.LocalFile(Uri.parse("content://media/$remoteId"))
            override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
        }

        private class Server(override val sourceId: String) : MusicDataSource, ExternalPlayback {
            override val type = SourceType.SUBSONIC
            override val displayName = sourceId
            override fun fullScan(): Flow<SourceBatch> = emptyFlow()
            override suspend fun resolvePlayback(remoteId: String) =
                PlaybackLocation.Remote(Uri.parse("http://$sourceId/stream/$remoteId"), "$sourceId:$remoteId")
            override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
            override fun externalStreamUrl(remoteId: String) = "http://$sourceId/stream/$remoteId"
            override fun externalMp3Stream(remoteId: String, maxKbps: Int) = ExternalStream(
                "http://$sourceId/stream/$remoteId?format=mp3&maxBitRate=$maxKbps",
                if (sourceId == "nd2") HLS else "audio/mpeg",
            )
            override fun externalCoverUrl(coverRemoteId: String, sizePx: Int) = "http://$sourceId/cover/$coverRemoteId"
        }

        /** Like a WebDAV share: the receiver can't load from it itself. */
        private fun share() = object : MusicDataSource {
            override val sourceId = "dav"
            override val type = SourceType.WEBDAV
            override val displayName = "dav"
            override fun fullScan(): Flow<SourceBatch> = emptyFlow()
            override suspend fun resolvePlayback(remoteId: String) =
                PlaybackLocation.Remote(Uri.parse("http://dav/$remoteId"), "dav:$remoteId")
            override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
        }

        private val all = listOf(local(), Server("nd"), Server("nd2"), share())

        override suspend fun all() = all
        override suspend fun get(sourceId: String) = all.firstOrNull { it.sourceId == sourceId }
    }
}
