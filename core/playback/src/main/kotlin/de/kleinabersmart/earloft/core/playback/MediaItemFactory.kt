package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.Artist
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.Playlist
import de.kleinabersmart.earloft.core.model.SmartPlaylist
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.model.SpokenMode

/**
 * Media IDs in the session's browse tree (concept 7.1).
 *
 * Songs in the browse tree carry their folder (`album:3/song:42`): on tap, Android Auto only sends the
 * media ID, and the whole list is then loaded from the folder as the queue ([inContext], [contextOf]).
 * In the queue itself songs are always called `song:<id>`. Books and episodes are called `spoken:<id>` in the browse tree
 * ([spoken]); only the session turns them into the files `book:<id>/<n>` ([BookIds]).
 */
internal object MediaIds {
    const val ROOT = "root"

    /** Tab "Recent" when more than one area is enabled: the newest from each area. */
    const val HOME = "home"
    const val MUSIC = "area:music"
    const val PODCASTS = "area:podcasts"
    const val BOOKS = "area:books"

    const val ALBUMS = "albums"
    const val ARTISTS = "artists"
    const val GENRES = "genres"
    const val PLAYLISTS = "playlists"
    const val FAVORITES = "favorites"

    /** Favorite albums or artists, as folders at the top of [FAVORITES]. */
    const val FAVORITE_ALBUMS = "favorites:albums"
    const val FAVORITE_ARTISTS = "favorites:artists"

    /** Albums with downloaded songs; each opens as [downloadedAlbum]. */
    const val DOWNLOADED = "downloaded"

    /** The configured music servers, each to turn on or off with a tap ([source]). */
    const val SOURCES = "sources"
    const val RECENT = "recent"
    const val LIBRARY = "library"

    const val EPISODES_CONTINUE = "podcasts:continue"
    const val EPISODES_NEW = "podcasts:new"
    const val FEEDS = "podcasts:feeds"
    const val EPISODES_DOWNLOADED = "podcasts:downloaded"

    const val BOOKS_CONTINUE = "books:continue"
    const val BOOKS_RECENT = "books:recent"
    const val BOOKS_ALL = "books:all"
    const val BOOKS_DOWNLOADED = "books:downloaded"

    /** "Library" tab when only books are enabled: all books and the downloaded ones. */
    const val BOOKS_LIBRARY = "books:library"
    const val AUTHORS = "books:authors"
    const val SERIES = "books:series"

    private const val SONG_PREFIX = "song:"
    private const val ALBUM_PREFIX = "album:"
    private const val ARTIST_PREFIX = "artist:"
    private const val GENRE_PREFIX = "genre:"
    private const val PLAYLIST_PREFIX = "playlist:"
    private const val SMART_PLAYLIST_PREFIX = "smart-playlist:"
    private const val SEARCH_PREFIX = "search:"
    private const val DOWNLOADED_ALBUM_PREFIX = "downloaded-album:"
    private const val SOURCE_PREFIX = "source:"
    private const val FEED_PREFIX = "feed:"
    private const val AUTHOR_PREFIX = "author:"
    private const val SERIES_PREFIX = "series:"
    private const val SPOKEN_PREFIX = "spoken:"
    private const val PODCASTS_PREFIX = "podcasts:"
    private const val BOOKS_PREFIX = "books:"
    private const val CONTEXT_SEPARATOR = '/'
    private const val POSITION_SEPARATOR = '#'
    private const val PLAY_SUFFIX = "/play"
    private const val SHUFFLE_SUFFIX = "/shuffle"

    private val MUSIC_FOLDERS =
        setOf(MUSIC, ALBUMS, ARTISTS, GENRES, PLAYLISTS, FAVORITES, FAVORITE_ALBUMS, FAVORITE_ARTISTS, RECENT, LIBRARY, DOWNLOADED, SOURCES)
    private val MUSIC_PREFIXES = listOf(
        SONG_PREFIX, ALBUM_PREFIX, ARTIST_PREFIX, GENRE_PREFIX, PLAYLIST_PREFIX, SMART_PLAYLIST_PREFIX, SEARCH_PREFIX,
        DOWNLOADED_ALBUM_PREFIX, SOURCE_PREFIX,
    )

    fun song(songId: Long) = "$SONG_PREFIX$songId"
    fun album(albumId: Long) = "$ALBUM_PREFIX$albumId"
    fun artist(artistId: Long) = "$ARTIST_PREFIX$artistId"
    fun playlist(playlistId: Long) = "$PLAYLIST_PREFIX$playlistId"

    /** A dynamic playlist: its songs are worked out from its rules when it is opened or played. */
    fun smartPlaylist(smartPlaylistId: Long) = "$SMART_PLAYLIST_PREFIX$smartPlaylistId"

    /** A genre; the name may contain slashes ("Rock/Pop"), but the folder only contains albums, no songs. */
    fun genre(name: String) = "$GENRE_PREFIX$name"
    fun genreName(mediaId: String): String? = mediaId.removePrefix(GENRE_PREFIX).takeIf { mediaId.startsWith(GENRE_PREFIX) }

    /** A podcast subscription; the subscription's ID may itself contain colons and slashes (subscriptions from the device). */
    fun feed(feedId: String) = "$FEED_PREFIX$feedId"
    fun feedId(mediaId: String): String? = mediaId.removePrefix(FEED_PREFIX).takeIf { mediaId.startsWith(FEED_PREFIX) }

    fun author(name: String) = "$AUTHOR_PREFIX$name"
    fun authorName(mediaId: String): String? = mediaId.removePrefix(AUTHOR_PREFIX).takeIf { mediaId.startsWith(AUTHOR_PREFIX) }

    fun series(name: String) = "$SERIES_PREFIX$name"
    fun seriesName(mediaId: String): String? = mediaId.removePrefix(SERIES_PREFIX).takeIf { mediaId.startsWith(SERIES_PREFIX) }

    /** A book or episode to play (tap in Android Auto). */
    fun spoken(bookId: Long) = "$SPOKEN_PREFIX$bookId"
    fun spokenId(mediaId: String): Long? = idAfter(SPOKEN_PREFIX, mediaId)

    /**
     * The area a folder or entry belongs to; `null` for the root, "Recent" and books/episodes
     * (`spoken:` – only the database knows whether it's a book or an episode).
     */
    fun areaOf(mediaId: String): SpokenMode? = when {
        mediaId in MUSIC_FOLDERS || MUSIC_PREFIXES.any { mediaId.startsWith(it) } -> SpokenMode.MUSIC
        mediaId == PODCASTS || mediaId.startsWith(PODCASTS_PREFIX) || mediaId.startsWith(FEED_PREFIX) -> SpokenMode.PODCASTS
        mediaId == BOOKS || mediaId.startsWith(BOOKS_PREFIX) || mediaId.startsWith(AUTHOR_PREFIX) ||
            mediaId.startsWith(SERIES_PREFIX) -> SpokenMode.BOOKS
        else -> null
    }

    /** Folder of the search results for [query]. */
    fun search(query: String) = "$SEARCH_PREFIX$query"
    fun searchQuery(mediaId: String): String? = mediaId.removePrefix(SEARCH_PREFIX).takeIf { mediaId.startsWith(SEARCH_PREFIX) }

    /**
     * Song [songId] as an entry of the folder [contextId], at [position] in it: a playlist may hold the same song twice, and a tap on
     * the second one starts there (review5 P17).
     */
    fun inContext(contextId: String, songId: Long, position: Int? = null) =
        "$contextId$CONTEXT_SEPARATOR${song(songId)}" + (position?.let { "$POSITION_SEPARATOR$it" } ?: "")

    /** The position [inContext] gave the song in its folder; `null` if none. */
    fun positionOf(mediaId: String): Int? =
        mediaId.substringAfterLast(CONTEXT_SEPARATOR).substringAfter(POSITION_SEPARATOR, "").toIntOrNull()

    /** The folder in which a song was offered; `null` for a plain song ID. */
    fun contextOf(mediaId: String): String? = mediaId.substringBeforeLast(CONTEXT_SEPARATOR, "").ifEmpty { null }

    /**
     * "Play" or "Shuffle" at the top of an album's or a (fixed or dynamic) playlist's folder [folderId]: the whole list from its
     * first title, or shuffled.
     */
    fun folderPlay(folderId: String, shuffle: Boolean) = folderId + if (shuffle) SHUFFLE_SUFFIX else PLAY_SUFFIX

    /** The folder and kind of a [folderPlay] entry; `null` for anything else. */
    fun folderPlayOf(mediaId: String): FolderPlay? {
        val shuffle = when {
            mediaId.endsWith(PLAY_SUFFIX) -> false
            mediaId.endsWith(SHUFFLE_SUFFIX) -> true
            else -> return null
        }
        val folderId = mediaId.substringBeforeLast(CONTEXT_SEPARATOR)
        if (!hasPlayEntries(folderId)) return null
        return FolderPlay(folderId, shuffle)
    }

    /** Whether [folderId]'s folder starts with [folderPlay] entries: an album or a fixed or dynamic playlist. */
    fun hasPlayEntries(folderId: String): Boolean =
        albumId(folderId) != null || playlistId(folderId) != null || smartPlaylistId(folderId) != null || downloadedAlbumId(folderId) != null

    /** An album in [DOWNLOADED]: only its downloaded songs. */
    fun downloadedAlbum(albumId: Long) = "$DOWNLOADED_ALBUM_PREFIX$albumId"
    fun downloadedAlbumId(mediaId: String): Long? = idAfter(DOWNLOADED_ALBUM_PREFIX, mediaId)

    /** A music server in [SOURCES]; a tap turns it on or off. The ID may contain any character (UUIDs, "local"). */
    fun source(sourceId: String) = "$SOURCE_PREFIX$sourceId"
    fun sourceId(mediaId: String): String? = mediaId.removePrefix(SOURCE_PREFIX).takeIf { mediaId.startsWith(SOURCE_PREFIX) && it.isNotEmpty() }

    fun songId(mediaId: String): Long? =
        idAfter(SONG_PREFIX, mediaId.substringAfterLast(CONTEXT_SEPARATOR).substringBefore(POSITION_SEPARATOR))
    fun albumId(mediaId: String): Long? = idAfter(ALBUM_PREFIX, mediaId)
    fun artistId(mediaId: String): Long? = idAfter(ARTIST_PREFIX, mediaId)
    fun playlistId(mediaId: String): Long? = idAfter(PLAYLIST_PREFIX, mediaId)
    fun smartPlaylistId(mediaId: String): Long? = idAfter(SMART_PLAYLIST_PREFIX, mediaId)

    private fun idAfter(prefix: String, mediaId: String): Long? =
        mediaId.removePrefix(prefix).takeIf { mediaId.startsWith(prefix) }?.toLongOrNull()
}

/** An album or playlist to start from the top of its folder ([MediaIds.folderPlay]). */
internal data class FolderPlay(val folderId: String, val shuffle: Boolean)

internal const val EXTRA_ALBUM_ID = "de.kleinabersmart.earloft.ALBUM_ID"

/** The song ID of an item created by [toMediaItem]. */
val MediaItem.songId: Long? get() = MediaIds.songId(mediaId)

/** The album ID of an item created by [toMediaItem]. */
val MediaMetadata.albumIdExtra: Long? get() = extras?.getLong(EXTRA_ALBUM_ID, -1L)?.takeIf { it >= 0 }

/**
 * The URI only points to `earloft://song/<id>` – which file or stream is played
 * is decided by [SongDataSource] only when loading.
 *
 * The cover is the [CoverProvider] URI ([CoverProvider.queueCoverUri]), which Android Auto and the system UI can also read
 * (media card); only the app itself can load `earloft://cover/…`, the session's bitmap loader understands both.
 */
fun Song.toMediaItem(): MediaItem = toMediaItem(MediaIds.song(id), CoverProvider.queueCoverUri(albumId))

internal fun Song.toBrowsableSongItem(context: Context, contextId: String, position: Int? = null): MediaItem =
    toMediaItem(MediaIds.inContext(contextId, id, position), CoverProvider.albumCoverUri(context, albumId))

private fun Song.toMediaItem(mediaId: String, artworkUri: Uri): MediaItem {
    val extras = Bundle().apply { putLong(EXTRA_ALBUM_ID, albumId) }
    return MediaItem.Builder()
        .setMediaId(mediaId)
        .setUri(AppUris.song(id))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(albumTitle)
                .setArtworkUri(artworkUri)
                .setTrackNumber(trackNumber)
                .setDiscNumber(discNumber)
                .setDurationMs(durationMs)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setExtras(extras)
                .build(),
        )
        .build()
}

internal fun Album.toBrowsableMediaItem(context: Context, mediaId: String = MediaIds.album(id)): MediaItem =
    MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(CoverProvider.albumCoverUri(context, id))
                .setIsBrowsable(true)
                // Not also playable: Android Auto would then play it on a tap and never open it (DHU, Auto 18.2). Its folder starts
                // with "Play" and "Shuffle" instead ([folderPlayItems]).
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
                .build(),
        )
        .build()

/**
 * "Play" and "Shuffle" at the top of an album's or a (fixed or dynamic) playlist's folder (concept 7.1): Android Auto can't offer
 * an item that is both a folder and playable, it only plays it.
 */
internal fun folderPlayItems(context: Context, folderId: String): List<MediaItem> = listOf(
    folderPlayItem(context, folderId, shuffle = false, R.string.browse_play, R.drawable.ic_browse_play),
    folderPlayItem(context, folderId, shuffle = true, R.string.browse_shuffle, R.drawable.ic_browse_shuffle),
)

private fun folderPlayItem(context: Context, folderId: String, shuffle: Boolean, @StringRes title: Int, @DrawableRes icon: Int): MediaItem =
    MediaItem.Builder()
        .setMediaId(MediaIds.folderPlay(folderId, shuffle))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(context.getString(title))
                .setArtworkUri(drawableUri(context, icon))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                .build(),
        )
        .build()

internal fun Artist.toBrowsableMediaItem(): MediaItem =
    folderMediaItem(MediaIds.artist(id), name, MediaMetadata.MEDIA_TYPE_ARTIST, gridChildren = true)

internal fun Genre.toBrowsableMediaItem(): MediaItem =
    folderMediaItem(MediaIds.genre(name), name, MediaMetadata.MEDIA_TYPE_GENRE, gridChildren = true)

internal fun Playlist.toBrowsableMediaItem(): MediaItem =
    folderMediaItem(MediaIds.playlist(id), name, MediaMetadata.MEDIA_TYPE_PLAYLIST)

internal fun SmartPlaylist.toBrowsableMediaItem(): MediaItem =
    folderMediaItem(MediaIds.smartPlaylist(id), name, MediaMetadata.MEDIA_TYPE_PLAYLIST)

/**
 * A folder in the browse tree. With [gridChildren] Android Auto shows its content as a grid instead of a list (cover folders
 * like albums, subscriptions, books).
 */
internal fun folderMediaItem(
    mediaId: String,
    title: String,
    mediaType: Int,
    gridChildren: Boolean = false,
    subtitle: String? = null,
    artworkUri: Uri? = null,
): MediaItem =
    MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(subtitle)
                .setArtworkUri(artworkUri)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(mediaType)
                .apply { if (gridChildren) setExtras(gridChildrenExtras()) }
                .build(),
        )
        .build()
