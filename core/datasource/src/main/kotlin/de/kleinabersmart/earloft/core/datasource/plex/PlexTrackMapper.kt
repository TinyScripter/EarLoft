package de.kleinabersmart.earloft.core.datasource.plex

import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.jellyfin.JellyfinTrackMapper
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexMetadata
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * IDs of a Plex track: `<ratingKey>.<partId>`. Favorites, plays, playlists and lyrics take the item ([ratingKey]), the stream the
 * file ([partId]). With both in the ID, playing needs no lookup, and the cast URL can be built without a request
 * (`datasource_webdav_plex.md` 4.10). If Plex replaces the file, the track gets a new ID; the sync attaches it to the same song.
 */
internal object PlexIds {
    private const val SEPARATOR = '.'

    fun track(ratingKey: String, partId: Long): String = "$ratingKey$SEPARATOR$partId"

    fun ratingKey(remoteId: String): String = remoteId.substringBefore(SEPARATOR)

    fun partId(remoteId: String): String? = remoteId.substringAfter(SEPARATOR, "").ifEmpty { null }

    /** The track's ID, `null` without a file (nothing to play). */
    fun of(item: PlexMetadata): String? {
        val partId = item.media.firstOrNull()?.parts?.firstOrNull()?.id?.takeIf { it > 0 } ?: return null
        return item.ratingKey.takeIf { it.isNotBlank() }?.let { track(it, partId) }
    }
}

/**
 * What a track takes from its album: Plex keeps the genres mostly there (771 of 1545 tracks on the test server have their own), and
 * only for albums is `addedAt` the time they came to Plex (for tracks it is the file's date).
 */
internal data class PlexAlbumInfo(
    val addedAtSec: Long?,
    val genres: List<String>,
    val year: Int?,
)

/** Converts Plex tracks (`type=10`) into [RawTrack]s (concept 16). */
internal object PlexTrackMapper {

    fun albumInfo(album: PlexMetadata): PlexAlbumInfo =
        PlexAlbumInfo(album.addedAt, album.genres.mapNotNull { it.tag.orBlankNull() }, album.year?.takeIf { it > 0 })

    /** `null` for an item without a file. */
    fun map(item: PlexMetadata, album: PlexAlbumInfo?, names: FallbackNames): RawTrack? {
        val remoteId = PlexIds.of(item) ?: return null
        val albumArtistName = item.grandparentTitle.orBlankNull()
        val isCompilation = FallbackNames.isVariousArtists(albumArtistName)
        // Plex gives no artist list, only texts; no guessing at separators (concept 6.5).
        val ownArtist = item.originalTitle.orBlankNull()
        val artistDisplay = ownArtist ?: albumArtistName ?: names.unknownArtist
        val artists = when {
            ownArtist != null -> listOf(RawArtist(ownArtist))
            albumArtistName != null && !isCompilation -> listOf(RawArtist(albumArtistName, remoteId = item.grandparentRatingKey.orBlankNull()))
            else -> listOf(RawArtist(artistDisplay))
        }
        val albumArtistDisplay = if (isCompilation) names.variousArtists else albumArtistName ?: artistDisplay
        val albumArtists = if (isCompilation) {
            listOf(RawArtist(names.variousArtists))
        } else {
            listOf(RawArtist(albumArtistDisplay, remoteId = item.grandparentRatingKey.orBlankNull().takeIf { albumArtistName != null }))
        }
        val media = item.media.firstOrNull()
        val part = media?.parts?.firstOrNull()
        val genres = item.genres.mapNotNull { it.tag.orBlankNull() }.ifEmpty { album?.genres.orEmpty() }
        return RawTrack(
            remoteId = remoteId,
            title = item.title.orBlankNull() ?: names.unknownTitle,
            artistDisplay = artistDisplay,
            artists = artists,
            albumTitle = item.parentTitle.orBlankNull() ?: names.unknownAlbum,
            albumArtistDisplay = albumArtistDisplay,
            albumArtists = albumArtists,
            albumRemoteId = item.parentRatingKey.orBlankNull(),
            isCompilation = isCompilation,
            discNumber = item.parentIndex?.takeIf { it > 0 } ?: 1,
            trackNumber = item.index?.takeIf { it > 0 } ?: 0,
            durationMs = item.duration ?: 0L,
            year = item.parentYear?.takeIf { it > 0 } ?: album?.year,
            genre = genres.firstOrNull(),
            genres = genres,
            // Plex' MBIDs come from its online matching, not from the file tags. A different match would keep the song apart from
            // the same tagged file on another server (MergeResolver: conflicting MBIDs), so they are left out (spike, 4.10).
            mbidTrack = null,
            mbidAlbum = null,
            coverRemoteId = item.thumb.orBlankNull() ?: item.parentThumb.orBlankNull(),
            mimeType = JellyfinTrackMapper.mimeTypeFor(part?.container ?: media?.container),
            bitRate = bitRate(media?.bitrate, part?.size, item.duration),
            sizeBytes = part?.size,
            lastModified = changeKey(item, album),
            dateAdded = (album?.addedAtSec ?: item.addedAt)?.times(MS_PER_SECOND),
            starredAt = starredAt(item),
        )
    }

    /**
     * In bit/s like the other sources. Plex names it in kbit/s and only for some formats (on the test server for MP3, not for Opus);
     * otherwise it is estimated from size and duration, so the app doesn't convert Opus 128 into Opus 128 over mobile data.
     */
    fun bitRate(kbps: Int?, sizeBytes: Long?, durationMs: Long?): Int? {
        kbps?.takeIf { it > 0 }?.let { return it * BITS_PER_KBIT }
        if (sizeBytes == null || durationMs == null || sizeBytes <= 0 || durationMs <= 0) return null
        return (sizeBytes * BITS_PER_BYTE * MS_PER_SECOND / durationMs).toInt()
    }

    /** Five stars count as favorite (E8); since when Plex says in `lastRatedAt`. */
    fun starredAt(item: PlexMetadata): Long? =
        if (isFavorite(item)) (item.lastRatedAt ?: 0L) * MS_PER_SECOND else null

    fun isFavorite(item: PlexMetadata): Boolean = item.userRating?.let { it >= PlexApi.FAVORITE_RATING } == true

    /** As with Jellyfin a hash over all adopted fields, without the favorite (the sync checks that separately). */
    private fun changeKey(item: PlexMetadata, album: PlexAlbumInfo?): Long {
        val media = item.media.firstOrNull()
        val part = media?.parts?.firstOrNull()
        val fingerprint = listOf(
            item.title, item.originalTitle, item.grandparentTitle, item.grandparentRatingKey, item.parentTitle, item.parentRatingKey,
            item.index, item.parentIndex, item.parentYear, item.duration, item.thumb, item.parentThumb,
            item.genres.joinToString { it.tag }, album?.genres?.joinToString(), album?.year, album?.addedAtSec,
            media?.container, media?.bitrate, part?.id, part?.size, part?.container,
        ).joinToString("\u0000")
        return ByteBuffer.wrap(MessageDigest.getInstance("MD5").digest(fingerprint.toByteArray(Charsets.UTF_8))).long
    }

    private fun String?.orBlankNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private const val MS_PER_SECOND = 1000L
    private const val BITS_PER_KBIT = 1000
    private const val BITS_PER_BYTE = 8L
}
