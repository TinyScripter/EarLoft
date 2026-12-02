package de.kleinabersmart.earloft.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.ui.spoken.BookLauncher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * Round play (with [playing] pause) button sitting at the bottom right of a cover; it is aligned via the [Modifier]. With [title]
 * (an album) it says what it plays: TalkBack otherwise read the same "Play, button" on every tile (review6 X76).
 */
@Composable
fun PlayPauseButton(
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @StringRes playDescription: Int = R.string.action_play,
    title: String? = null,
) {
    FilledTonalIconButton(onClick = onClick, modifier = modifier.size(36.dp)) {
        if (playing) {
            Icon(
                painterResource(DesignR.drawable.ic_pause),
                contentDescription = if (title == null) stringResource(R.string.action_pause) else stringResource(R.string.action_pause_title, title),
            )
        } else {
            Icon(
                painterResource(DesignR.drawable.ic_play),
                contentDescription = if (title == null) stringResource(playDescription) else stringResource(R.string.shelf_play, title),
            )
        }
    }
}

/**
 * The album the music queue was started with, or null if it mixes albums (playlist, mix, songs added in between) or a book is
 * loaded. A playlist that happens to stand on a song of an album doesn't count as "this album is loaded".
 *
 * The queue counts as the album if it begins with its songs, the current title is one of them, and none of the album comes
 * after them: songs appended at the end – the endless mix behind the last track, or "Add to queue" – keep it the album.
 */
internal fun PlayerState.queuedAlbumId(): Long? {
    if (spoken != null || queue.isEmpty()) return null
    val albumId = queue.first().albumId ?: return null
    val albumEnd = queue.indexOfFirst { it.albumId != albumId }.takeIf { it >= 0 } ?: queue.size
    if (currentIndex !in 0 until albumEnd) return null
    for (i in albumEnd until queue.size) if (queue[i].albumId == albumId) return null
    return albumId
}

/**
 * Whether the album run at the start of the queue ([queuedAlbumId]) holds all of the album's [albumSongIds], in any order (cast with
 * shuffle): a playlist that begins with some songs of the album isn't the album (review5 8.16 U4).
 */
internal fun PlayerState.holdsWholeAlbum(albumSongIds: Collection<Long>): Boolean {
    val albumId = queue.firstOrNull()?.albumId ?: return false
    val run = queue.takeWhile { it.albumId == albumId }.map { it.songId }
    return run.size == albumSongIds.size && run.toSet() == albumSongIds.toSet()
}

/**
 * [holdsWholeAlbum] while casting: against the whole queue ([queueSongIds], also the titles the receiver doesn't hold yet) and only
 * the album's songs the player can play ([playable]). The receiver holds at most 50 titles, and a queue started there leaves out what
 * it can't cast; compared with the receiver's window, ▶ on the tile started such an album anew instead of resuming it (review6 X69).
 */
internal fun holdsWholeAlbum(queueSongIds: List<Long>, albumSongIds: Collection<Long>, playable: Set<Long>): Boolean {
    val album = albumSongIds.toSet()
    val expected = album.filterTo(HashSet()) { it in playable }
    if (expected.isEmpty()) return false
    val run = queueSongIds.takeWhile { it in album }
    return run.size == expected.size && run.toSet() == expected
}

/**
 * Play/pause for tiles in the overviews that have no ViewModel of their own for it (albums, search).
 * If the album or episode is playing, the button pauses; if it is loaded and paused, it resumes; otherwise it starts.
 * An album counts as loaded only if the queue is exactly this album ([queuedAlbumId], [holdsWholeAlbum]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayControlViewModel @Inject constructor(
    private val library: LibraryRepository,
    private val playback: PlaybackConnection,
    private val launcher: BookLauncher,
) : ViewModel() {

    /** The album currently playing as the whole queue (not: paused). */
    val playingAlbumId: StateFlow<Long?> = playback.state
        .map { if (it.isPlaying) it.queuedAlbumId() else null }
        .distinctUntilChanged()
        .flatMapLatest { albumId -> if (albumId == null) flowOf(null) else whileLoaded(albumId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * [albumId] while it plays as the whole queue. The album's songs come from a flow of their own: the state changes far more often than
     * the album, and a song added to or removed from the album since counts (review6 X69: a cache of them was never refreshed).
     */
    private fun whileLoaded(albumId: Long): Flow<Long?> =
        combine(playback.state, library.album(albumId).map { album -> album?.songs?.map { it.id } }.distinctUntilChanged(), ::Pair)
            .mapLatest { (state, songIds) ->
                albumId.takeIf { songIds != null && state.isPlaying && state.queuedAlbumId() == albumId && holdsWholeAlbum(state, songIds) }
            }
            .distinctUntilChanged()

    /** [PlayerState.holdsWholeAlbum]; while casting against the whole queue and what the receiver can play (review6 X69). */
    private suspend fun holdsWholeAlbum(state: PlayerState, albumSongIds: List<Long>): Boolean =
        if (!state.isRemote) {
            state.holdsWholeAlbum(albumSongIds)
        } else {
            holdsWholeAlbum(playback.queueSongIds(), albumSongIds, playback.playableSongIds(albumSongIds))
        }

    /** The book or episode currently playing (not: paused). */
    val playingBookId: StateFlow<Long?> = playback.state
        .map { if (it.isPlaying) it.spoken?.bookId else null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun playOrPauseAlbum(albumId: Long) {
        viewModelScope.launch {
            val state = playback.state.value
            val songs = library.album(albumId).first()?.songs ?: return@launch
            if (state.queuedAlbumId() == albumId && holdsWholeAlbum(state, songs.map { it.id })) {
                playback.togglePlayPause()
            } else {
                playback.play(songs)
            }
        }
    }

    /** All songs of the [albumIds], album by album in this order (e.g. a shelf of the library). */
    fun playAlbums(albumIds: List<Long>) {
        viewModelScope.launch {
            val songs = library.songsOfAlbums(albumIds)
            if (songs.isNotEmpty()) playback.play(songs)
        }
    }

    fun playOrPauseBook(bookId: Long) {
        if (playback.state.value.spoken?.bookId == bookId) playback.togglePlayPause() else launcher.play(bookId)
    }
}
