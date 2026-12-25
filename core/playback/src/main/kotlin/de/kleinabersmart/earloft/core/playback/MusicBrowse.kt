package de.kleinabersmart.earloft.core.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.common.foldedSortKey
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.model.SongOfflineState
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** The music part of the browse tree (concept 7.1); [BrowseTree] checks whether music is enabled. */
@Singleton
internal class MusicBrowse @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val playlistRepository: PlaylistRepository,
    private val smartPlaylistRepository: SmartPlaylistRepository,
    private val favoritesRepository: FavoritesRepository,
    private val downloadRepository: DownloadRepository,
    private val serverRepository: ServerRepository,
) {
    /** The random order a dynamic playlist was last listed in. */
    private val smartSeeds = SmartPlaylistSeeds()

    /**
     * Content of a music folder; `null` if [parentId] isn't one. [firstPage]: the folder is being opened, not paged through (a
     * dynamic playlist in random order mixes anew only then).
     */
    suspend fun children(parentId: String, firstPage: Boolean = true): List<MediaItem>? = when {
        parentId == MediaIds.RECENT -> recentAlbums(RECENT_ALBUMS)
        parentId == MediaIds.LIBRARY -> listOf(
            folderMediaItem(MediaIds.ALBUMS, context.getString(R.string.albums), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, gridChildren = true),
            folderMediaItem(MediaIds.ARTISTS, context.getString(R.string.artists), MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
            folderMediaItem(MediaIds.GENRES, context.getString(R.string.genres), MediaMetadata.MEDIA_TYPE_FOLDER_GENRES),
            // Without symbols like the folders above.
        ) + musicExtraFolders().map { it.copy(icon = null).toMediaItem(context) }
        parentId == MediaIds.DOWNLOADED -> downloadedAlbums().map { it.toBrowsableMediaItem(context, MediaIds.downloadedAlbum(it.id)) }
        parentId == MediaIds.SOURCES -> musicSources().map { it.toSourceItem() }
        parentId == MediaIds.ALBUMS -> libraryRepository.albums().first().map { it.toBrowsableMediaItem(context) }
        parentId == MediaIds.ARTISTS -> libraryRepository.artists().first().map { it.toBrowsableMediaItem() }
        parentId == MediaIds.GENRES -> libraryRepository.genres().first().map { it.toBrowsableMediaItem() }
        parentId == MediaIds.PLAYLISTS -> playlistFolders().map { it.second }
        parentId == MediaIds.FAVORITES -> favoriteFolders() + favoritesRepository.favorites().first().map { it.toBrowsableSongItem(context, parentId) }
        parentId == MediaIds.FAVORITE_ALBUMS -> favoritesRepository.favoriteAlbums().first().map { it.toBrowsableMediaItem(context) }
        parentId == MediaIds.FAVORITE_ARTISTS -> favoritesRepository.favoriteArtists().first().map { it.toBrowsableMediaItem() }
        MediaIds.genreName(parentId) != null ->
            libraryRepository.albumsOfGenre(MediaIds.genreName(parentId)!!).first().map { it.toBrowsableMediaItem(context) }
        MediaIds.artistId(parentId) != null ->
            libraryRepository.artist(MediaIds.artistId(parentId)!!).first()?.albums.orEmpty().map { it.toBrowsableMediaItem(context) }
        MediaIds.smartPlaylistId(parentId) != null -> MediaIds.smartPlaylistId(parentId)!!.let { id ->
            smartPlaylistRepository.songsNow(id, smartSeeds.listing(id, firstPage))
                .mapIndexed { position, song -> song.toBrowsableSongItem(context, parentId, position) }
                .withPlayEntries(parentId)
        }
        // With the position: a playlist may hold a song twice (review5 P17).
        else -> songsOf(parentId)?.mapIndexed { position, song -> song.toBrowsableSongItem(context, parentId, position) }
            ?.let { songs -> if (MediaIds.hasPlayEntries(parentId)) songs.withPlayEntries(parentId) else songs }
    }

    /** "Play" and "Shuffle" above the songs of an album or playlist [folderId], if it has any; the positions only count the songs. */
    private fun List<MediaItem>.withPlayEntries(folderId: String): List<MediaItem> =
        if (isEmpty()) this else folderPlayItems(context, folderId) + this

    /**
     * Folders of the favorite albums and artists above the favorite songs, only if there are any. A song from the favorites
     * still only enqueues the favorite songs ([songsOf]). Counted as in the folder itself, i.e. without albums and artists of
     * disabled servers: otherwise an empty folder would open (review V15).
     */
    private suspend fun favoriteFolders(): List<MediaItem> = listOfNotNull(
        folderMediaItem(MediaIds.FAVORITE_ALBUMS, context.getString(R.string.albums), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, gridChildren = true)
            .takeIf { favoritesRepository.favoriteAlbums().first().isNotEmpty() },
        folderMediaItem(MediaIds.FAVORITE_ARTISTS, context.getString(R.string.artists), MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS)
            .takeIf { favoritesRepository.favoriteArtists().first().isNotEmpty() },
    )

    /** Fixed and dynamic playlists mixed in alphabetical order, with their names (voice commands). */
    suspend fun playlistFolders(): List<Pair<String, MediaItem>> {
        val fixed = playlistRepository.playlists().first().map { it.name to it.toBrowsableMediaItem() }
        val smart = smartPlaylistRepository.getAll().map { it.name to it.toBrowsableMediaItem() }
        return (fixed + smart).sortedBy { it.first.foldedSortKey() }
    }

    /** Recently played albums; without listening history the most recently added. */
    suspend fun recentAlbums(limit: Int): List<MediaItem> =
        libraryRepository.recentlyPlayedAlbums(limit).first()
            .ifEmpty { libraryRepository.recentlyAddedAlbums(limit).first() }
            .map { it.toBrowsableMediaItem(context) }

    /**
     * The songs of a folder (album, playlist, favorites, search results); `null` if [folderId] is not a song list. A dynamic playlist
     * in random order comes as last listed ([asListed], a tap on one of its songs) or in a new order (a voice command).
     */
    suspend fun songsOf(folderId: String, asListed: Boolean = true): List<Song>? = when {
        folderId == MediaIds.FAVORITES -> favoritesRepository.favorites().first()
        MediaIds.searchQuery(folderId) != null -> libraryRepository.search(MediaIds.searchQuery(folderId)!!).songs
        MediaIds.albumId(folderId) != null -> libraryRepository.album(MediaIds.albumId(folderId)!!).first()?.songs.orEmpty()
        MediaIds.downloadedAlbumId(folderId) != null -> {
            val statuses = downloadRepository.songStatuses().first()
            albumSongs(MediaIds.downloadedAlbumId(folderId)!!).filter { statuses[it.id].state == SongOfflineState.DOWNLOADED }
        }
        MediaIds.playlistId(folderId) != null ->
            playlistRepository.playlist(MediaIds.playlistId(folderId)!!).first()?.entries.orEmpty().map { it.song }
        // Only what can play right now.
        MediaIds.smartPlaylistId(folderId) != null -> MediaIds.smartPlaylistId(folderId)!!.let { id ->
            smartPlaylistRepository.songsNow(id, smartSeeds.playing(id, asListed))
        }
        else -> null
    }

    /**
     * Albums with at least one downloaded song, in the order of the library. Only those the library shows: the download list
     * also holds albums of disabled servers.
     */
    private suspend fun downloadedAlbums(): List<Album> {
        val downloaded = downloadRepository.downloadedAlbums().first().filter { it.downloadedSongs > 0 }.map { it.album.id }.toHashSet()
        if (downloaded.isEmpty()) return emptyList()
        return libraryRepository.albums().first().filter { it.id in downloaded }
    }

    /** The music servers; music on the device is a setting of its own and not switched here. */
    private suspend fun musicSources(): List<ServerInfo> = serverRepository.servers().first().filter { it.type.isServer }

    /**
     * A source as an entry with a switch next to it (a custom browse action in Android Auto): the entry itself neither plays nor
     * opens, since Android Auto would switch to the player on a playable one (DHU, Auto 18.2). The switch offers the opposite of the
     * current state ([ACTION_SOURCE_ON], [ACTION_SOURCE_OFF]), its symbol shows the state; the subtitle says it in words.
     */
    @OptIn(UnstableApi::class) // setSupportedCommands: the browse actions of the entry.
    private fun ServerInfo.toSourceItem(): MediaItem = MediaItem.Builder()
        .setMediaId(MediaIds.source(sourceId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(name)
                .setArtist(context.getString(if (enabled) R.string.source_on else R.string.source_off))
                .setArtworkUri(drawableUri(context, R.drawable.ic_browse_sources))
                .setIsBrowsable(false)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                .setSupportedCommands(listOf(if (enabled) ACTION_SOURCE_OFF else ACTION_SOURCE_ON))
                .build(),
        )
        .build()

    /** The entry of the music source [sourceId]; `null` if it doesn't exist. */
    suspend fun sourceItem(sourceId: String): MediaItem? = musicSources().firstOrNull { it.sourceId == sourceId }?.toSourceItem()

    /** Switches the music source [sourceId] on or off; the source after the switch, `null` if it doesn't exist. */
    suspend fun setSource(sourceId: String, enabled: Boolean): ServerInfo? {
        val source = musicSources().firstOrNull { it.sourceId == sourceId } ?: return null
        if (source.enabled != enabled) serverRepository.setEnabled(sourceId, enabled)
        return source.copy(enabled = enabled)
    }

    /** The number of entries in [MediaIds.SOURCES], for notifying the change. */
    suspend fun sourceCount(): Int = musicSources().size

    /** All songs of an artist (their albums and their songs on others), album by album by year – as on the artist page. */
    suspend fun artistSongs(artistId: Long): List<Song> = libraryRepository.songsOfArtist(artistId)

    suspend fun albumSongs(albumId: Long): List<Song> = libraryRepository.album(albumId).first()?.songs.orEmpty()

    /** Songs of the genre [name] in random order (voice command). */
    suspend fun shuffledGenre(name: String, limit: Int): List<Song> = libraryRepository.songsOfGenre(name).shuffled().take(limit)

    /** Shuffled favorites; without favorites the whole library shuffled (voice command without a term). */
    suspend fun shuffledFavorites(limit: Int): List<Song> {
        val favorites = favoritesRepository.favorites().first()
        return favorites.ifEmpty { libraryRepository.songs().first() }.shuffled().take(limit)
    }

    private companion object {
        const val RECENT_ALBUMS = 50
    }
}
