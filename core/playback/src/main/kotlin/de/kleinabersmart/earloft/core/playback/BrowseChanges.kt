package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.data.podcast.EpisodeQueue
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.TrackDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import javax.inject.Inject

/**
 * Folders of the browse tree ([BrowseTree]) whose content changes without the playback: favorites, playlists, the library, books,
 * new episodes, subscriptions, downloads and the music servers. Android Auto keeps a list, above all a tab, until it is told of a change: a song just given a
 * heart was missing in "Favorites", an episode that arrived on the way in "New episodes", the albums of a server just switched off
 * stayed.
 */
internal class BrowseChanges @Inject constructor(
    private val favoritesRepository: FavoritesRepository,
    private val libraryRepository: LibraryRepository,
    private val playlistRepository: PlaylistRepository,
    private val smartPlaylistRepository: SmartPlaylistRepository,
    private val episodeQueue: EpisodeQueue,
    private val podcastRepository: PodcastRepository,
    private val bookRepository: BookRepository,
    private val downloadRepository: DownloadRepository,
    private val serverRepository: ServerRepository,
) {
    /** The folders that changed, as soon as they did; collected only while a car shows them ([whileConnected]). */
    fun folders(): Flow<List<String>> = listOf(
        favoritesRepository.favorites().map { songs -> songs.map { it.id } }.changing(MediaIds.FAVORITES),
        // With the list above: the folders of the favorite albums and artists come and go there.
        favoritesRepository.favoriteAlbums().map { albums -> albums.map { it.id } }.changing(MediaIds.FAVORITE_ALBUMS, MediaIds.FAVORITES),
        favoritesRepository.favoriteArtists().map { artists -> artists.map { it.id } }.changing(MediaIds.FAVORITE_ARTISTS, MediaIds.FAVORITES),
        // What the lists show, not their songs: a playlist is read anew when it is opened.
        playlistRepository.playlists().map { playlists -> playlists.map { it.id to it.name } }.changing(MediaIds.PLAYLISTS),
        smartPlaylistRepository.observeAll().map { playlists -> playlists.map { it.id to it.name } }.changing(MediaIds.PLAYLISTS),
        libraryRepository.albums().libraryChanges(),
        bookRepository.books().bookChanges(),
        // The queue rearranged on the phone.
        episodeQueue.order.changing(MediaIds.EPISODES_CONTINUE),
        podcastRepository.newestOpenEpisodes(PodcastBrowse.NEW_LIMIT).map { episodes -> episodes.map { it.book.id } }.changing(MediaIds.EPISODES_NEW),
        podcastRepository.feeds.map { feeds -> feeds.map { it.id to it.title } }.changing(MediaIds.FEEDS),
        // The entries of the new episodes carry a mark for the download.
        podcastRepository.downloadedIds().changing(MediaIds.EPISODES_DOWNLOADED, MediaIds.EPISODES_NEW),
        bookRepository.downloads().map { downloads -> downloads.filterValues { it.state == TrackDownload.DONE || it.partial }.keys }
            .changing(MediaIds.BOOKS_DOWNLOADED),
        downloadRepository.downloadedAlbums().map { albums -> albums.filter { it.downloadedSongs > 0 }.mapTo(HashSet()) { it.album.id } }
            .changing(MediaIds.DOWNLOADED),
        serverRepository.servers().sourceChanges(),
    ).merge().flowOn(Dispatchers.Default)
}

/** Music folders made from the albums of the library. */
internal val LIBRARY_FOLDERS = listOf(MediaIds.ALBUMS, MediaIds.ARTISTS, MediaIds.GENRES)

/** Folders made from the list of books. */
internal val BOOK_FOLDERS = listOf(MediaIds.BOOKS_ALL, MediaIds.BOOKS_RECENT, MediaIds.AUTHORS, MediaIds.SERIES)

/** [LIBRARY_FOLDERS] whenever albums came, went or were renamed, mostly with a sync; plays and favorites don't count. */
internal fun Flow<List<Album>>.libraryChanges(): Flow<List<String>> =
    map { albums -> albums.map { it.id to it.title } }.changing(*LIBRARY_FOLDERS.toTypedArray())

/** [BOOK_FOLDERS] whenever books came, went or were renamed; the progress doesn't count, it changes all the time while listening. */
internal fun Flow<List<BookWithProgress>>.bookChanges(): Flow<List<String>> =
    map { books -> books.map { it.book.id to it.book.title }.sortedBy { it.first } }.changing(*BOOK_FOLDERS.toTypedArray())

/** Music folders whose content depends on which sources are switched on, and the list of the sources itself. */
internal val SOURCE_FOLDERS = listOf(
    MediaIds.SOURCES, MediaIds.ALBUMS, MediaIds.ARTISTS, MediaIds.GENRES, MediaIds.PLAYLISTS, MediaIds.FAVORITES, MediaIds.RECENT, MediaIds.HOME,
    MediaIds.DOWNLOADED,
)

/** [SOURCE_FOLDERS] whenever a music server is switched on or off, added or removed; a sync alone doesn't count. */
internal fun Flow<List<ServerInfo>>.sourceChanges(): Flow<List<String>> =
    map { sources -> sources.associate { it.sourceId to it.enabled } }.changing(*SOURCE_FOLDERS.toTypedArray())

/** [folders] with every change of this content; the first one is what the car fetches itself. Several in a row count as one. */
@OptIn(FlowPreview::class)
internal fun Flow<Any>.changing(vararg folders: String): Flow<List<String>> =
    distinctUntilChanged().drop(1).debounce(CHANGE_DEBOUNCE_MS).map { folders.asList() }

/** [changes] only while the flow says `true` (a car is connected): on the phone alone nothing is observed. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<Boolean>.whileConnected(changes: () -> Flow<T>): Flow<T> =
    distinctUntilChanged().flatMapLatest { connected -> if (connected) changes() else emptyFlow() }

internal const val CHANGE_DEBOUNCE_MS = 1_000L
