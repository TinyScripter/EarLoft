package de.kleinabersmart.earloft.core.datasource.tags

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import de.kleinabersmart.earloft.core.model.ReplayGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTagsTest {

    private fun text(id: String, vararg values: String) = TextInformationFrame(id, null, values.toList())

    @Test
    fun `id3 v2_4 frames`() {
        val tags = FileTags.from(
            listOf(
                Metadata(
                    text("TIT2", "Mondlicht"),
                    text("TPE1", "Anna", "Bernd"),
                    text("TALB", "Nachtstücke"),
                    text("TPE2", "Anna & Bernd"),
                    text("TRCK", "3/12"),
                    text("TPOS", "2/2"),
                    text("TDRC", "2016-05-20"),
                    text("TCON", "Jazz", "Swing"),
                    text("TCMP", "1"),
                    TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-6.50 dB")),
                    ApicFrame("image/jpeg", null, 3, byteArrayOf(1)),
                ),
            ),
        )

        assertEquals("Mondlicht", tags.title)
        assertEquals(listOf("Anna", "Bernd"), tags.artists)
        assertEquals("Nachtstücke", tags.album)
        assertEquals(listOf("Anna & Bernd"), tags.albumArtists)
        assertEquals(3, tags.trackNumber)
        assertEquals(2, tags.discNumber)
        assertEquals(2016, tags.year)
        assertEquals(listOf("Jazz", "Swing"), tags.genres)
        assertTrue(tags.isCompilation)
        assertEquals(ReplayGain(trackGainDb = -6.5f), tags.replayGain)
        assertTrue(tags.hasPicture)
    }

    @Test
    fun `id3 v2_2 and v2_3 names`() {
        val v22 = FileTags.from(listOf(Metadata(text("TT2", "Alt"), text("TP1", "Band"), text("TAL", "Album"), text("TYE", "1987"))))
        assertEquals("Alt", v22.title)
        assertEquals(listOf("Band"), v22.artists)
        assertEquals("Album", v22.album)
        assertEquals(1987, v22.year)

        assertEquals(2003, FileTags.from(listOf(Metadata(text("TYER", "2003")))).year)
    }

    @Test
    fun `vorbis comments repeat a key for several values`() {
        val tags = FileTags.from(
            listOf(
                Metadata(
                    VorbisComment("TITLE", "Duett"),
                    VorbisComment("ARTIST", "Anna"),
                    VorbisComment("artist", "Bernd"),
                    VorbisComment("ALBUM", "Zweistimmig"),
                    VorbisComment("ALBUMARTIST", "Anna & Bernd"),
                    VorbisComment("TRACKNUMBER", "07"),
                    VorbisComment("DISCNUMBER", "1"),
                    VorbisComment("DATE", "2001"),
                    VorbisComment("GENRE", "Jazz"),
                    VorbisComment("GENRE", "Jazz"),
                    VorbisComment("COMPILATION", "0"),
                    VorbisComment("R128_TRACK_GAIN", "-1536"),
                ),
            ),
        )

        assertEquals("Duett", tags.title)
        assertEquals(listOf("Anna", "Bernd"), tags.artists)
        assertEquals(listOf("Anna & Bernd"), tags.albumArtists)
        assertEquals(7, tags.trackNumber)
        assertEquals(listOf("Jazz"), tags.genres)
        assertFalse(tags.isCompilation)
        assertEquals(ReplayGain(trackGainDb = -1f), tags.replayGain)
    }

    @Test
    fun `album artist written as a user frame and musicbrainz ids`() {
        val recording = "11111111-2222-3333-4444-555555555555"
        val tags = FileTags.from(
            listOf(
                Metadata(
                    TextInformationFrame("TXXX", "ALBUM ARTIST", listOf("Various Artists")),
                    TextInformationFrame("TXXX", "MusicBrainz Track Id", listOf(recording)),
                    InternalFrame("com.apple.iTunes", "MusicBrainz Album Id", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                ),
            ),
        )

        assertEquals(listOf("Various Artists"), tags.albumArtists)
        assertEquals(recording, tags.recordingMbid)
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", tags.releaseMbid)
    }

    @Test
    fun `the first block with a value wins and blanks count as missing`() {
        val tags = FileTags.from(
            listOf(
                Metadata(text("TIT2", "  "), text("TPE1", "")),
                Metadata(text("TIT2", "Second"), text("TPE1", "Band")),
                Metadata(text("TIT2", "Third")),
            ),
        )

        assertEquals("Second", tags.title)
        assertEquals(listOf("Band"), tags.artists)
    }

    @Test
    fun `numbers, years and genres`() {
        assertNull(FileTags.leadingNumber("0/12"))
        assertNull(FileTags.leadingNumber("A1"))
        assertEquals(12, FileTags.leadingNumber(" 12 "))
        assertEquals(2016, FileTags.yearOf("20.05.2016"))
        assertEquals(2016, FileTags.yearOf("20160520"))
        assertNull("no date", FileTags.yearOf("20161399"))
        assertNull(FileTags.yearOf("unknown"))
        assertEquals("Rock", FileTags.genreName("(17)Rock"))
        assertNull(FileTags.genreName("(17)"))
        assertNull(FileTags.genreName("17"))
        assertEquals("Hip-Hop", FileTags.genreName(" Hip-Hop "))
    }

    @Test
    fun `no tags at all`() {
        assertEquals(FileTags(), FileTags.from(emptyList()))
    }
}
