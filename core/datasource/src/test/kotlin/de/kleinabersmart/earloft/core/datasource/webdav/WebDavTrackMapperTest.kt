package de.kleinabersmart.earloft.core.datasource.webdav

import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.datasource.tags.FileTags
import de.kleinabersmart.earloft.core.datasource.tags.RemoteFileTags
import de.kleinabersmart.earloft.core.model.ReplayGain
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavTrackMapperTest {

    private val names = FallbackNames("Unknown title", "Unknown artist", "Unknown album", "Various artists")

    private fun file(path: String, size: Long = 1000, etag: String? = null, contentType: String? = null) =
        DavEntry(path = path, isFolder = false, size = size, lastModified = 1_700_000_000_000, etag = etag, contentType = contentType)

    private fun map(folder: String, vararg files: Pair<DavEntry, RemoteFileTags?>, folderCover: String? = null, parentCover: String? = null) =
        WebDavTrackMapper.map(
            folderPath = folder,
            files = files.toList(),
            folderCover = folderCover,
            parentCover = parentCover,
            lastModified = WebDavTrackMapper.lastModified(files.map { it.first }, emptyList()),
            names = names,
        )

    private fun tags(
        title: String? = null,
        artists: List<String> = emptyList(),
        album: String? = null,
        albumArtists: List<String> = emptyList(),
        compilation: Boolean = false,
        picture: Boolean = false,
    ) = RemoteFileTags(
        FileTags(title = title, artists = artists, album = album, albumArtists = albumArtists, isCompilation = compilation, hasPicture = picture),
        durationMs = 200_000,
    )

    @Test
    fun `tags win, the album artist comes from its tag`() {
        val read = RemoteFileTags(
            FileTags(
                title = "Mondlicht", artists = listOf("Testband"), album = "Nachtstücke", albumArtists = listOf("Testband"),
                trackNumber = 3, discNumber = 2, year = 2016, genres = listOf("Rock", "Pop"), replayGain = ReplayGain(trackGainDb = -6.5f),
                recordingMbid = "rec", releaseMbid = "rel",
            ),
            durationMs = 200_000,
        )
        val track = map("Other/Folder", file("Other/Folder/x.mp3", size = 5_000_000) to read).single()

        assertEquals("Other/Folder/x.mp3", track.remoteId)
        assertEquals("Mondlicht", track.title)
        assertEquals("Nachtstücke", track.albumTitle)
        assertEquals("Testband", track.albumArtistDisplay)
        assertEquals(2, track.discNumber)
        assertEquals(3, track.trackNumber)
        assertEquals(2016, track.year)
        assertEquals("Rock", track.genre)
        assertEquals(listOf("Rock", "Pop"), track.genres)
        assertEquals(-6.5f, track.rgTrackGainDb)
        assertEquals("rec", track.mbidTrack)
        assertEquals("rel", track.mbidAlbum)
        assertEquals(200_000L, track.durationMs)
        assertEquals(5_000_000L, track.sizeBytes)
        // 5 MB in 200 s = 200 kbit/s.
        assertEquals(200_000, track.bitRate)
        assertEquals("audio/mpeg", track.mimeType)
        assertFalse(track.isCompilation)
    }

    @Test
    fun `without tags the names of file and folders stand in`() {
        val tracks = map(
            "Musik/Testband/Ohne Tags",
            file("Musik/Testband/Ohne Tags/03 - Dritter Titel.flac") to null,
            file("Musik/Testband/Ohne Tags/1-04 Vierter.flac") to null,
            file("Musik/Testband/Ohne Tags/2001 A Space Odyssey.flac") to null,
        )

        assertEquals(listOf("Dritter Titel", "Vierter", "2001 A Space Odyssey"), tracks.map { it.title })
        assertEquals(listOf(3, 4, 0), tracks.map { it.trackNumber })
        assertEquals(listOf(1, 1, 1), tracks.map { it.discNumber })
        assertTrue(tracks.all { it.albumTitle == "Ohne Tags" && it.artistDisplay == "Testband" && it.albumArtistDisplay == "Testband" })
        assertTrue(tracks.all { it.durationMs == 0L && it.bitRate == null && it.coverRemoteId == null })
    }

    @Test
    fun `different artists without an album artist make a compilation of the folder`() {
        val tracks = map(
            "Sampler",
            file("Sampler/1.mp3") to tags(artists = listOf("A"), album = "Hits"),
            file("Sampler/2.mp3") to tags(artists = listOf("B"), album = "Hits"),
        )

        assertTrue(tracks.all { it.isCompilation && it.albumArtistDisplay == "Various artists" })
    }

    @Test
    fun `an unreadable file joins the album of its folder without making it a compilation`() {
        val tracks = map(
            "Kaputte Dateien",
            file("Kaputte Dateien/01 Zufallsbytes.mp3") to null,
            file("Kaputte Dateien/02 heil.mp3") to tags(title = "Heil", artists = listOf("Testband Kaputt"), album = "Kaputte Dateien"),
        )

        assertTrue(tracks.none { it.isCompilation })
        assertTrue(tracks.all { it.albumTitle == "Kaputte Dateien" && it.albumArtistDisplay == "Testband Kaputt" })
        assertEquals("Unknown artist", tracks.first().artistDisplay)
    }

    @Test
    fun `the compilation flag or a various artists album artist make a compilation, another album artist does not`() {
        val flagged = map("S", file("S/1.mp3") to tags(artists = listOf("A"), album = "X", compilation = true)).single()
        val various = map("S", file("S/1.mp3") to tags(artists = listOf("A"), album = "X", albumArtists = listOf("VA"))).single()
        val duet = map(
            "D",
            file("D/1.mp3") to tags(artists = listOf("Anna"), album = "Duette", albumArtists = listOf("Anna & Bernd")),
            file("D/2.mp3") to tags(artists = listOf("Bernd"), album = "Duette", albumArtists = listOf("Anna & Bernd")),
        )

        assertTrue(flagged.isCompilation)
        assertEquals("Various artists", flagged.albumArtistDisplay)
        assertTrue(various.isCompilation)
        assertEquals("Various artists", various.albumArtistDisplay)
        assertTrue(duet.none { it.isCompilation })
        assertTrue(duet.all { it.albumArtistDisplay == "Anna & Bernd" })
    }

    @Test
    fun `a disc folder belongs to the album above it and shares its picture`() {
        val tracks = map(
            "Band/Album/CD2",
            file("Band/Album/CD2/01 Eins.mp3") to null,
            parentCover = "Band/Album/cover.jpg",
        )
        val plain = map("Band/Album", file("Band/Album/01 Eins.mp3") to null, parentCover = "Band/folder.jpg").single()

        assertEquals("Album", tracks.single().albumTitle)
        assertEquals("Band", tracks.single().artistDisplay)
        assertEquals(2, tracks.single().discNumber)
        assertEquals("Band/Album/cover.jpg", tracks.single().coverRemoteId)
        // The artist folder's picture is not the album's.
        assertNull(plain.coverRemoteId)
    }

    @Test
    fun `the folder picture comes before the embedded one, which has a cover ID of its own`() {
        val withFolder = map("A", file("A/1.mp3") to tags(title = "x", picture = true), folderCover = "A/cover.jpg").single()
        val embedded = map("A", file("A/1.mp3") to tags(title = "x", picture = true)).single()
        val none = map("A", file("A/1.mp3") to tags(title = "x")).single()

        assertEquals("A/cover.jpg", withFolder.coverRemoteId)
        assertEquals("/A/1.mp3", embedded.coverRemoteId)
        assertEquals("A/1.mp3", WebDavTrackMapper.embeddedPictureFile(embedded.coverRemoteId!!))
        assertNull(WebDavTrackMapper.embeddedPictureFile("A/1.mp3"))
        assertNull(none.coverRemoteId)
    }

    @Test
    fun `picture files by priority, case does not matter`() {
        fun cover(vararg names: String) = WebDavTrackMapper.coverImage(names.map { file("A/$it") })?.name

        assertEquals("Cover.JPG", cover("back.jpg", "folder.png", "Cover.JPG"))
        assertEquals("folder.png", cover("folder.png", "front.webp"))
        assertNull(cover("back.jpg", "booklet.pdf", "cover.gif"))
    }

    @Test
    fun `any change in a folder changes every file of it, an unchanged folder keeps its values`() {
        val a = file("A/1.mp3", etag = "\"a\"")
        val b = file("A/2.mp3", etag = "\"b\"")
        val before = WebDavTrackMapper.lastModified(listOf(a, b), emptyList())
        val again = WebDavTrackMapper.lastModified(listOf(b, a), emptyList())
        val changed = WebDavTrackMapper.lastModified(listOf(a, b.copy(etag = "\"b2\"")), emptyList())
        val newCover = WebDavTrackMapper.lastModified(listOf(a, b), listOf(file("A/cover.jpg")))

        assertEquals(before, again)
        assertNotEquals(before.getValue(a.path), changed.getValue(a.path))
        assertNotEquals(before.getValue(a.path), newCover.getValue(a.path))
        assertNotEquals(before.getValue(a.path), before.getValue(b.path))
        assertTrue(before.values.all { Math.floorMod(it, 100L) == WebDavTrackMapper.TAGS_VERSION })
    }

    @Test
    fun `without an etag size and date count`() {
        val a = file("A/1.mp3")
        val before = WebDavTrackMapper.lastModified(listOf(a), emptyList())

        assertNotEquals(before, WebDavTrackMapper.lastModified(listOf(a.copy(size = 1001)), emptyList()))
        assertNotEquals(before, WebDavTrackMapper.lastModified(listOf(a.copy(lastModified = 1)), emptyList()))
    }

    @Test
    fun `audio files by extension, the player's formats only`() {
        assertTrue(WebDavTrackMapper.isAudio(file("a.MP3", contentType = "application/octet-stream")))
        assertTrue(WebDavTrackMapper.isAudio(file("a.opus")))
        assertFalse(WebDavTrackMapper.isAudio(file("a.m4b")))
        assertFalse(WebDavTrackMapper.isAudio(file("a.wma")))
        assertFalse(WebDavTrackMapper.isAudio(file("a.lrc")))
        assertFalse(WebDavTrackMapper.isAudio(file("._a.mp3")))
        assertFalse(WebDavTrackMapper.isAudio(DavEntry("a.mp3", isFolder = true)))
        assertEquals("audio/flac", WebDavTrackMapper.mimeType(file("a.flac", contentType = "application/octet-stream")))
        assertEquals("audio/x-flac", WebDavTrackMapper.mimeType(file("a.flac", contentType = "audio/x-flac; charset=binary")))
    }

    @Test
    fun `NAS and hidden folders are skipped`() {
        listOf("@eaDir", "#recycle", "#snapshot", "\$RECYCLE.BIN", ".versteckt").forEach {
            assertTrue(it, WebDavTrackMapper.isSkippedFolder(it))
        }
        assertFalse(WebDavTrackMapper.isSkippedFolder("Musik"))
    }
}
