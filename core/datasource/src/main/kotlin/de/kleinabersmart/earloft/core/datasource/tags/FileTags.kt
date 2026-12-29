package de.kleinabersmart.earloft.core.datasource.tags

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import de.kleinabersmart.earloft.core.datasource.local.EmbeddedTags
import de.kleinabersmart.earloft.core.model.ReplayGain

/**
 * All tags of a music file that the app reads itself, for sources without a server that has read them already (a WebDAV share,
 * `datasource_webdav_plex.md` 2.4). Local music gets most of these from MediaStore instead. Empty values are `null` or empty lists.
 */
data class FileTags(
    val title: String? = null,
    /** Each value of the artist tag; a tag that holds several artists in one string stays one entry. */
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val albumArtists: List<String> = emptyList(),
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    /** `TCMP`, `COMPILATION` or the MP4 `cpil` flag. */
    val isCompilation: Boolean = false,
    val recordingMbid: String? = null,
    val releaseMbid: String? = null,
    val artistMbid: String? = null,
    val albumArtistMbid: String? = null,
    val replayGain: ReplayGain? = null,
    val lyrics: String? = null,
    /** The file carries a picture (ID3 `APIC`, FLAC/Vorbis picture, MP4 `covr`). */
    val hasPicture: Boolean = false,
    /** `TCOM`/`COMPOSER`; audiobooks name their narrator here (concept 12.1). */
    val composer: String? = null,
) {
    @OptIn(UnstableApi::class)
    companion object {
        /**
         * Reads the entries of all tracks; the first value found wins, except for artists and genres, which collect the values of
         * the first entry that has any. ID3v2.2 (three letters), v2.3/2.4, Vorbis comments and MP4 (which Media3 hands over as ID3
         * text frames) are understood alike.
         */
        fun from(metadata: List<Metadata>): FileTags {
            val texts = LinkedHashMap<String, List<String>>()
            fun put(key: String, values: List<String>) {
                val clean = values.map { it.trim() }.filter { it.isNotEmpty() }
                if (clean.isNotEmpty()) texts.putIfAbsent(key, clean)
            }
            val vorbis = LinkedHashMap<String, MutableList<String>>()
            var hasPicture = false
            for (block in metadata) {
                for (i in 0 until block.length()) {
                    when (val entry = block[i]) {
                        // Vorbis repeats a key for several values (ARTIST=A, ARTIST=B): all of them count.
                        is VorbisComment -> vorbis.getOrPut(entry.key.uppercase()) { mutableListOf() } += entry.value
                        is TextInformationFrame -> {
                            val description = entry.description
                            if (entry.id == "TXXX" || entry.id == "TXX") {
                                if (description != null) put("TXXX:" + description.uppercase(), entry.values)
                            } else {
                                put(ID3_ALIASES[entry.id] ?: entry.id, entry.values)
                            }
                        }
                        is InternalFrame -> put("TXXX:" + entry.description.uppercase(), listOf(entry.text))
                        is ApicFrame, is PictureFrame -> hasPicture = true
                    }
                }
            }
            vorbis.forEach { (key, values) -> put("V:$key", values) }

            fun first(vararg keys: String) = keys.firstNotNullOfOrNull { texts[it]?.firstOrNull() }
            fun all(vararg keys: String) = keys.firstNotNullOfOrNull { texts[it] }.orEmpty().distinct()

            val embedded = EmbeddedTags.from(metadata)
            val flat = Metadata(metadata.flatMap { block -> (0 until block.length()).map { block[it] } })
            return FileTags(
                title = first("TIT2", "V:TITLE"),
                artists = all("TPE1", "V:ARTIST", "V:ARTISTS"),
                album = first("TALB", "V:ALBUM"),
                albumArtists = all("TPE2", "V:ALBUMARTIST", "V:ALBUM ARTIST", "V:ALBUM_ARTIST", "TXXX:ALBUMARTIST", "TXXX:ALBUM ARTIST"),
                trackNumber = first("TRCK", "V:TRACKNUMBER", "V:TRACK")?.let(::leadingNumber),
                discNumber = first("TPOS", "V:DISCNUMBER", "V:DISC")?.let(::leadingNumber),
                year = first("TDRC", "TYER", "TDOR", "V:DATE", "V:YEAR", "V:ORIGINALDATE")?.let(::yearOf),
                genres = all("TCON", "V:GENRE").mapNotNull(::genreName).distinct(),
                // ffmpeg writes the flag of an ID3v2.4 file as a user frame named after it.
                isCompilation = first("TCMP", "V:COMPILATION", "TXXX:COMPILATION", "TXXX:TCMP")?.let(::isTrue) == true,
                recordingMbid = embedded.recordingMbid,
                releaseMbid = embedded.releaseMbid,
                artistMbid = embedded.artistMbid,
                albumArtistMbid = embedded.albumArtistMbid,
                replayGain = flat.replayGain(),
                lyrics = embedded.lyrics,
                hasPicture = hasPicture,
                composer = first("TCOM", "V:COMPOSER"),
            )
        }

        /** ID3v2.2 frame IDs and the v2.3 year under the names of v2.4. */
        private val ID3_ALIASES = mapOf(
            "TT2" to "TIT2", "TP1" to "TPE1", "TP2" to "TPE2", "TAL" to "TALB", "TRK" to "TRCK", "TPA" to "TPOS",
            "TYE" to "TYER", "TCO" to "TCON", "TCP" to "TCMP", "TCM" to "TCOM",
        )

        private val LEADING_NUMBER = Regex("""^\s*(\d+)""")
        private val YEAR = Regex("""(?<!\d)(\d{4})(?!\d)""")

        /** `20160520`, as some download tools write it. */
        private val COMPACT_DATE = Regex("""(?<!\d)(\d{4})(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])(?!\d)""")
        private val ID3V1_GENRE = Regex("""^\((\d+)\)(.*)$""")

        /** `"3/12"` → 3; 0 counts as missing. */
        internal fun leadingNumber(value: String): Int? =
            LEADING_NUMBER.find(value)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

        /** `"2016-05-20"`, `"2016"`, `"20160520"` or `"20.05.2016"` → 2016. */
        internal fun yearOf(value: String): Int? =
            (YEAR.find(value) ?: COMPACT_DATE.find(value))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

        /**
         * An ID3v1 reference such as `"(17)Rock"` keeps its text; one without text (`"(17)"`, `"17"`) is dropped rather than shown
         * as a number.
         */
        internal fun genreName(value: String): String? {
            val text = ID3V1_GENRE.find(value)?.groupValues?.get(2) ?: value
            return text.trim().takeIf { it.isNotEmpty() && it.toIntOrNull() == null }
        }

        private fun isTrue(value: String): Boolean = value.trim().let { it == "1" || it.equals("true", ignoreCase = true) }
    }
}
