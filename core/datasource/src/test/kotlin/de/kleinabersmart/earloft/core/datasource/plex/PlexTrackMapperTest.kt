package de.kleinabersmart.earloft.core.datasource.plex

import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.network.plex.PlexMedia
import de.kleinabersmart.earloft.core.network.plex.PlexMetadata
import de.kleinabersmart.earloft.core.network.plex.PlexPart
import de.kleinabersmart.earloft.core.network.plex.PlexTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexTrackMapperTest {

    private val names = FallbackNames("Unknown title", "Unknown artist", "Unknown album", "Various artists")

    private fun track(
        ratingKey: String = "1213",
        partId: Long = 1123,
        originalTitle: String? = null,
        albumArtist: String? = "Amy Macdonald",
        genres: List<String> = emptyList(),
        userRating: Float? = null,
        container: String = "ogg",
    ) = PlexMetadata(
        ratingKey = ratingKey,
        type = "track",
        title = "Fire",
        originalTitle = originalTitle,
        parentRatingKey = "1210",
        parentTitle = "The Human Demands",
        grandparentRatingKey = "1138",
        grandparentTitle = albumArtist,
        index = 1,
        parentIndex = 2,
        parentYear = 2020,
        duration = 255_388,
        addedAt = 315_529_200,
        thumb = "/library/metadata/1210/thumb/1796638380",
        userRating = userRating,
        lastRatedAt = 1_796_643_357,
        media = listOf(PlexMedia(id = 1123, container = container, audioCodec = "opus", parts = listOf(PlexPart(partId, size = 4_417_146)))),
        genres = genres.map(::PlexTag),
    )

    private val album = PlexAlbumInfo(addedAtSec = 1_796_638_321, genres = listOf("Pop/Rock"), year = 2020)

    @Test
    fun `the ID carries the item and the file`() {
        val mapped = PlexTrackMapper.map(track(), album, names)!!

        assertEquals("1213.1123", mapped.remoteId)
        assertEquals("1213", PlexIds.ratingKey(mapped.remoteId))
        assertEquals("1123", PlexIds.partId(mapped.remoteId))
        assertEquals("1210", mapped.albumRemoteId)
        assertEquals(2, mapped.discNumber)
        assertEquals(1, mapped.trackNumber)
        assertEquals(255_388L, mapped.durationMs)
        assertEquals("audio/ogg", mapped.mimeType)
        assertEquals(4_417_146L, mapped.sizeBytes)
        assertEquals("/library/metadata/1210/thumb/1796638380", mapped.coverRemoteId)
    }

    @Test
    fun `the bit rate is in bit per second, estimated from size and duration if Plex names none`() {
        // Opus: no bitrate from Plex; 4 417 146 bytes in 255.388 s.
        assertEquals(138_366, PlexTrackMapper.map(track(), album, names)!!.bitRate)
        val mp3 = track().copy(media = listOf(PlexMedia(id = 1, container = "mp3", bitrate = 320, parts = listOf(PlexPart(5, size = 10)))))
        assertEquals(320_000, PlexTrackMapper.map(mp3, album, names)!!.bitRate)
        assertNull(PlexTrackMapper.bitRate(null, null, 1000))
    }

    @Test
    fun `a track without a file is left out`() {
        assertNull(PlexTrackMapper.map(track().copy(media = emptyList()), album, names))
    }

    @Test
    fun `the album artist is the track artist unless the track names its own`() {
        val plain = PlexTrackMapper.map(track(), album, names)!!
        assertEquals("Amy Macdonald", plain.artistDisplay)
        assertEquals("1138", plain.artists.single().remoteId)
        assertEquals("1138", plain.albumArtists.single().remoteId)

        val featuring = PlexTrackMapper.map(track(originalTitle = "Coldplay feat. Ayra Starr", albumArtist = "Coldplay"), album, names)!!
        assertEquals("Coldplay feat. Ayra Starr", featuring.artistDisplay)
        // No guessing at separators: one artist, without a server ID (it is not Plex' artist item).
        assertEquals(listOf("Coldplay feat. Ayra Starr"), featuring.artists.map { it.name })
        assertNull(featuring.artists.single().remoteId)
        assertEquals("Coldplay", featuring.albumArtistDisplay)
    }

    @Test
    fun `various artists make a compilation`() {
        val mapped = PlexTrackMapper.map(track(originalTitle = "Someone", albumArtist = "Various Artists"), album, names)!!

        assertTrue(mapped.isCompilation)
        assertEquals("Various artists", mapped.albumArtistDisplay)
        assertNull(mapped.albumArtists.single().remoteId)
    }

    @Test
    fun `genres come from the album if the track has none, the date added always from the album`() {
        val withoutOwn = PlexTrackMapper.map(track(), album, names)!!
        assertEquals(listOf("Pop/Rock"), withoutOwn.genres)
        // The track's addedAt is the file date (1980 here); the album's is when it came to Plex.
        assertEquals(1_796_638_321_000L, withoutOwn.dateAdded)

        val own = PlexTrackMapper.map(track(genres = listOf("Indie")), album, names)!!
        assertEquals(listOf("Indie"), own.genres)

        assertEquals(315_529_200_000L, PlexTrackMapper.map(track(), null, names)!!.dateAdded)
    }

    @Test
    fun `only five stars count as favorite`() {
        assertEquals(1_796_643_357_000L, PlexTrackMapper.map(track(userRating = 10f), album, names)!!.starredAt)
        assertNull(PlexTrackMapper.map(track(userRating = 8f), album, names)!!.starredAt)
        assertNull(PlexTrackMapper.map(track(), album, names)!!.starredAt)
    }

    @Test
    fun `MBIDs from Plex' matching are not adopted`() {
        val mapped = PlexTrackMapper.map(track(), album, names)!!

        assertNull(mapped.mbidTrack)
        assertNull(mapped.mbidAlbum)
    }

    @Test
    fun `the change key follows the fields but not the rating`() {
        val base = PlexTrackMapper.map(track(), album, names)!!.lastModified

        assertEquals(base, PlexTrackMapper.map(track(userRating = 10f), album, names)!!.lastModified)
        assertNotEquals(base, PlexTrackMapper.map(track(partId = 9999), album, names)!!.lastModified)
        assertNotEquals(base, PlexTrackMapper.map(track(), album.copy(genres = listOf("Jazz")), names)!!.lastModified)
    }
}
