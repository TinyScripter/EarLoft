package de.kleinabersmart.earloft.core.datasource.webdav

import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.datasource.local.PlayableFormats
import de.kleinabersmart.earloft.core.datasource.tags.RemoteFileTags
import de.kleinabersmart.earloft.core.network.webdav.DavEntry
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Turns the files of one folder of a share into [RawTrack]s (`datasource_webdav_plex.md` 3.3). The library comes from the tags; what
 * a file doesn't say comes from its name and folders, so that a file without tags (or one that couldn't be read) stays playable.
 */
internal object WebDavTrackMapper {

    /**
     * Version of the tag reading, in the last two digits of `lastModified` (like `MediaStoreTrackMapper.TAGS_VERSION`): whoever adopts
     * more from the tags or changes the rules below increments it, and every file is read once more.
     * 2: years from dates without separators ("20160520").
     */
    const val TAGS_VERSION = 2L

    /** Audio files by extension: servers often call them `application/octet-stream`. Formats the player can't read are missing. */
    private val AUDIO_TYPES = mapOf(
        "mp3" to "audio/mpeg",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "wav" to "audio/wav",
        "mka" to "audio/x-matroska",
    )

    /** Audiobook files (`datasource_webdav_plex.md` 5): not songs in a music share. */
    private val BOOK_ONLY_TYPES = mapOf("m4b" to "audio/mp4")

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    /** Picture files that stand for the album of their folder, in this order (`datasource_webdav_plex.md` 3.4). */
    private val COVER_NAMES = listOf("cover", "folder", "front", "album")

    /** NAS recycle bins, thumbnails and snapshots; hidden folders (`.`) as well. */
    private val SKIPPED_FOLDERS = setOf("@eadir", "#recycle", "#snapshot", "\$recycle.bin", "lost+found", "@recycle")

    private val DISC_FOLDER = Regex("""(?i)^(cd|disc|disk|dvd)\s*[-_]?\s*(\d{1,2})\b.*""")
    private val LEADING_NUMBER = Regex("""^\s*(?:(\d{1,2})[-.](\d{1,3})|(\d{1,3}))(?!\d)\s*[-._)]*\s*""")

    fun isSkippedFolder(name: String): Boolean = name.startsWith(".") || name.lowercase() in SKIPPED_FOLDERS

    fun isAudio(entry: DavEntry): Boolean =
        !entry.isFolder && !entry.name.startsWith(".") && extension(entry.name) in AUDIO_TYPES &&
            PlayableFormats.isPlayable(mimeType(entry))

    /** An audio file of an audiobook share: the music formats and `m4b`. */
    fun isBookAudio(entry: DavEntry): Boolean =
        !entry.isFolder && !entry.name.startsWith(".") && extension(entry.name).let { it in AUDIO_TYPES || it in BOOK_ONLY_TYPES } &&
            PlayableFormats.isPlayable(mimeType(entry))

    /** The folder's picture for the album: `cover.jpg` before `folder.png` and so on; `null` without one. */
    fun coverImage(entries: List<DavEntry>): DavEntry? {
        val images = entries.filter { !it.isFolder && extension(it.name) in IMAGE_EXTENSIONS }
        return COVER_NAMES.firstNotNullOfOrNull { name -> images.firstOrNull { it.name.substringBeforeLast('.').equals(name, ignoreCase = true) } }
    }

    fun isImage(path: String): Boolean = extension(path.substringAfterLast('/')) in IMAGE_EXTENSIONS

    /**
     * Cover ID of the picture embedded in the file at [path]: the path with a leading `/`, which no path below the share has. A song's
     * plain path is no cover: the artwork falls back to it for songs without one (`ArtworkRepository`), and it would open the file
     * every time.
     */
    fun embeddedPicture(path: String): String = "/$path"

    /** The file of a cover ID from [embeddedPicture]; `null` for other IDs. */
    fun embeddedPictureFile(coverRemoteId: String): String? = coverRemoteId.takeIf { it.startsWith("/") }?.drop(1)

    /**
     * The `lastModified` of each audio file of a folder: a hash over the file (ETag, or size and date without one) **and** the whole
     * folder (names and states of its audio and picture files). Any change in the folder rereads all its files, so the rules that look at
     * the whole folder (album artist, compilation, cover) stay right; an album is a few files.
     */
    fun lastModified(audio: List<DavEntry>, images: List<DavEntry>): Map<String, Long> {
        val folder = (audio + images).sortedBy { it.path }.joinToString("\u0001") { "${it.name}\u0000${state(it)}" }
        return audio.associate { it.path to versioned(hash("$folder\u0002${state(it)}")) }
    }

    /**
     * One folder's files with their tags (`null` = not readable). [folderCover]/[parentCover]: the picture file of this folder or, for
     * disc folders (`CD1`, `Disc 2`), of the album folder above.
     */
    fun map(
        folderPath: String,
        files: List<Pair<DavEntry, RemoteFileTags?>>,
        folderCover: String?,
        parentCover: String?,
        lastModified: Map<String, Long>,
        names: FallbackNames,
    ): List<RawTrack> {
        val folders = folderPath.split('/').filter { it.isNotEmpty() }
        val discFolder = folders.lastOrNull()?.let { DISC_FOLDER.matchEntire(it) }
        // A disc folder's album is the folder above it.
        val albumFolders = if (discFolder != null) folders.dropLast(1) else folders
        val folderAlbum = albumFolders.lastOrNull()
        val folderArtist = albumFolders.dropLast(1).lastOrNull()

        val drafts = files.map { (entry, read) -> draft(entry, read, folderAlbum, folderArtist, discFolder, names) }
        // Album artist without a tag: one artist for the album in this folder, otherwise "Various artists" (like local music). Only
        // artists from tags count: a file that couldn't be read doesn't make its album a compilation, and takes the album's artist.
        val artistsPerAlbum = drafts.groupBy { it.album }.mapValues { (_, tracks) ->
            tracks.filter { it.taggedArtists }.ifEmpty { tracks }.map { it.artists }.distinctBy { it.joinToString(" & ") }
        }
        val cover = folderCover ?: parentCover?.takeIf { discFolder != null }

        return drafts.map { d ->
            val albumArtistsFromTracks = artistsPerAlbum.getValue(d.album)
            val compilation = d.taggedCompilation ||
                (d.taggedAlbumArtists.isEmpty() && albumArtistsFromTracks.size > 1) ||
                d.taggedAlbumArtists.any { FallbackNames.isVariousArtists(it) }
            val albumArtists = when {
                d.taggedAlbumArtists.isNotEmpty() && !d.taggedAlbumArtists.all { FallbackNames.isVariousArtists(it) } -> d.taggedAlbumArtists
                compilation -> listOf(names.variousArtists)
                else -> albumArtistsFromTracks.single()
            }
            val tags = d.read?.tags
            val gain = tags?.replayGain
            val durationMs = d.read?.durationMs ?: 0L
            val size = d.entry.size
            RawTrack(
                remoteId = d.entry.path,
                title = d.title,
                artistDisplay = d.artistDisplay,
                artists = d.artists.mapIndexed { i, name -> RawArtist(name, mbid = tags?.artistMbid?.takeIf { i == 0 && d.artists.size == 1 }) },
                albumTitle = d.album,
                albumArtistDisplay = albumArtists.joinToString(" & "),
                albumArtists = albumArtists.map { RawArtist(it, mbid = tags?.albumArtistMbid?.takeIf { albumArtists.size == 1 }) },
                isCompilation = compilation,
                discNumber = d.disc,
                trackNumber = d.track,
                durationMs = durationMs,
                year = tags?.year,
                genre = tags?.genres?.firstOrNull(),
                genres = tags?.genres.orEmpty(),
                mbidTrack = tags?.recordingMbid,
                mbidAlbum = tags?.releaseMbid,
                rgTrackGainDb = gain?.trackGainDb,
                rgTrackPeak = gain?.trackPeak,
                rgAlbumGainDb = gain?.albumGainDb,
                rgAlbumPeak = gain?.albumPeak,
                // The folder's picture first (no need to open the file); otherwise the file's own, if it has one.
                coverRemoteId = cover ?: embeddedPicture(d.entry.path).takeIf { tags?.hasPicture == true },
                mimeType = mimeType(d.entry),
                // In bit/s like the other sources; includes the tags, close enough for the display.
                bitRate = if (size != null && durationMs > 0) (size * BITS_PER_BYTE * MS_PER_SECOND / durationMs).toInt() else null,
                sizeBytes = size,
                lastModified = lastModified[d.entry.path],
                dateAdded = d.entry.createdAt ?: d.entry.lastModified,
            )
        }
    }

    /**
     * A file that is known with this `lastModified` already: the sync only marks it as seen and ignores everything else
     * (`MergeResolver.merge`), so nothing is read for it.
     */
    fun unchanged(entry: DavEntry, lastModified: Long, names: FallbackNames) = RawTrack(
        remoteId = entry.path,
        title = names.unknownTitle,
        artistDisplay = names.unknownArtist,
        artists = emptyList(),
        albumTitle = names.unknownAlbum,
        albumArtistDisplay = names.unknownArtist,
        albumArtists = emptyList(),
        durationMs = 0,
        sizeBytes = entry.size,
        lastModified = lastModified,
    )

    fun mimeType(entry: DavEntry): String? =
        entry.contentType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.startsWith("audio/") }
            ?: extension(entry.name).let { AUDIO_TYPES[it] ?: BOOK_ONLY_TYPES[it] }

    private class Draft(
        val entry: DavEntry,
        val read: RemoteFileTags?,
        val title: String,
        val artists: List<String>,
        val album: String,
        val taggedAlbumArtists: List<String>,
        val taggedCompilation: Boolean,
        val disc: Int,
        val track: Int,
    ) {
        val artistDisplay: String get() = artists.joinToString(" & ")

        /** The artists come from the file's tags, not from its folder. */
        val taggedArtists: Boolean get() = read?.tags?.artists?.isNotEmpty() == true
    }

    private fun draft(
        entry: DavEntry,
        read: RemoteFileTags?,
        folderAlbum: String?,
        folderArtist: String?,
        discFolder: MatchResult?,
        names: FallbackNames,
    ): Draft {
        val tags = read?.tags
        val baseName = entry.name.substringBeforeLast('.')
        val numbered = LEADING_NUMBER.find(baseName)?.takeIf { it.value.isNotBlank() && it.range.last < baseName.length - 1 }
        // "1-03 Title" (disc and track) or "03 Title".
        val nameDisc = numbered?.groupValues?.get(1)?.toIntOrNull()
        val nameTrack = numbered?.let { it.groupValues[2].toIntOrNull() ?: it.groupValues[3].toIntOrNull() }
        val nameTitle = numbered?.let { baseName.substring(it.range.last + 1) }?.trim()?.ifEmpty { null } ?: baseName
        return Draft(
            entry = entry,
            read = read,
            title = tags?.title ?: nameTitle.ifBlank { names.unknownTitle },
            artists = tags?.artists?.takeIf { it.isNotEmpty() } ?: listOf(folderArtist ?: names.unknownArtist),
            album = tags?.album ?: folderAlbum ?: names.unknownAlbum,
            taggedAlbumArtists = tags?.albumArtists.orEmpty(),
            taggedCompilation = tags?.isCompilation == true,
            disc = (tags?.discNumber ?: nameDisc ?: discFolder?.groupValues?.get(2)?.toIntOrNull() ?: 1).coerceAtLeast(1),
            track = tags?.trackNumber ?: nameTrack ?: 0,
        )
    }

    private fun state(entry: DavEntry): String = entry.etag ?: "${entry.size}:${entry.lastModified}"

    private fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    private fun hash(text: String): Long =
        ByteBuffer.wrap(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))).long

    /** Room for [TAGS_VERSION] in the last two digits. */
    private fun versioned(hash: Long): Long = Math.floorDiv(hash, 100L) * 100L + TAGS_VERSION

    private const val BITS_PER_BYTE = 8L
    private const val MS_PER_SECOND = 1000L
}
