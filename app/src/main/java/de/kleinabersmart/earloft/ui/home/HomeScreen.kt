package de.kleinabersmart.earloft.ui.home

import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.ScrollToTopEffect
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SavedMusicQueue
import de.kleinabersmart.earloft.ui.components.AlbumArt
import de.kleinabersmart.earloft.ui.components.PlayPauseButton
import de.kleinabersmart.earloft.ui.player.PlayerViewModel
import de.kleinabersmart.earloft.ui.spoken.AwayFromStart
import de.kleinabersmart.earloft.ui.spoken.rememberFrontRow
import de.kleinabersmart.earloft.ui.spoken.rowItemAnimation
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.Artist
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.ui.components.AlbumCard
import de.kleinabersmart.earloft.ui.components.ArtistCard
import de.kleinabersmart.earloft.ui.components.EmptyAreaHint
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.components.PlayControlViewModel
import de.kleinabersmart.earloft.ui.components.PreviewAlbum
import de.kleinabersmart.earloft.ui.components.Shelf
import de.kleinabersmart.earloft.ui.components.ShelfInset
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.ui.recap.RecapCardState
import de.kleinabersmart.earloft.ui.recap.recapCard
import de.kleinabersmart.earloft.ui.recap.rememberRecapCard

@Composable
fun HomeScreen(
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onOpenQueue: () -> Unit,
    onAddServer: () -> Unit,
    onOpenRecap: (SpokenMode, Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = hiltViewModel(),
    playerViewModel: PlayerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playControl: PlayControlViewModel = hiltViewModel()
    val playingAlbumId by playControl.playingAlbumId.collectAsStateWithLifecycle()
    val playerState by playerViewModel.state.collectAsStateWithLifecycle()
    val savedMusic by playerViewModel.savedMusicQueue.collectAsStateWithLifecycle()
    val upNext = remember(
        playerState.current, playerState.queue, playerState.currentIndex, playerState.showsPlayOrder, playerState.laterIndices,
    ) { upNext(playerState) }
    // If no song is loaded (a book or episode or nothing at all, e.g. after a book ended while casting), the
    // row shows the saved music queue; a tap resumes the music there. No button to the queue page,
    // which shows the player.
    val queue = if (playerState.current == null) {
        savedMusic?.let { saved ->
            QueueRowState(
                entries = upNext(saved),
                currentIndex = saved.index,
                isPlaying = false,
                onItemClick = playerViewModel::resumeMusic,
                onOpen = null,
            )
        }
    } else {
        QueueRowState(
            entries = upNext,
            currentIndex = playerState.currentIndex,
            isPlaying = playerState.isPlaying,
            onItemClick = { index ->
                if (index == playerState.currentIndex) playerViewModel.togglePlayPause() else playerViewModel.skipToQueueItem(index)
            },
            onOpen = onOpenQueue,
        )
    }
    HomeContent(
        state = state,
        onAlbumClick = onAlbumClick,
        onArtistClick = onArtistClick,
        onAddServer = onAddServer,
        playingAlbumId = playingAlbumId,
        onPlayAlbum = playControl::playOrPauseAlbum,
        queue = queue,
        recap = rememberRecapCard(SpokenMode.MUSIC),
        onOpenRecap = onOpenRecap,
        modifier = modifier,
    )
}

/** A title of the "Queue" row; [index] is its position in the queue (unique, even with duplicate titles). */
@Immutable
data class UpNext(val index: Int, val entry: QueueEntry)

/**
 * The "Queue" row: the current title and the following ones ([entries]); while spoken content plays, the saved
 * music title and the following ones. Without [onOpen] there's no button to the queue page.
 */
@Immutable
class QueueRowState(
    val entries: List<UpNext>,
    val currentIndex: Int,
    val isPlaying: Boolean,
    val onItemClick: (Int) -> Unit,
    val onOpen: (() -> Unit)?,
)

/**
 * The current title and the next ones in the order the queue view shows them (with shuffle the playback order,
 * [PlayerState.displayOrder]). Empty while no music is playing (e.g. with a book).
 */
internal fun upNext(state: PlayerState): List<UpNext> {
    if (state.current == null || state.currentIndex !in state.queue.indices) return emptyList()
    val order = state.displayOrder
    return order.drop(order.indexOf(state.currentIndex).coerceAtLeast(0)).take(UP_NEXT_COUNT).map { UpNext(it, state.queue[it]) }
}

/** The saved title of the music queue and the next ones (with shuffle in the saved playback order), while a book or episode is loaded. */
internal fun upNext(saved: SavedMusicQueue): List<UpNext> =
    saved.upcomingIndices().take(UP_NEXT_COUNT).map { UpNext(it, saved.entries[it]) }

private const val UP_NEXT_COUNT = 20

@Composable
private fun HomeContent(
    state: HomeUiState,
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onAddServer: () -> Unit,
    modifier: Modifier = Modifier,
    playingAlbumId: Long? = null,
    onPlayAlbum: ((Long) -> Unit)? = null,
    queue: QueueRowState? = null,
    recap: RecapCardState? = null,
    onOpenRecap: (SpokenMode, Int) -> Unit = { _, _ -> },
) {
    Column(modifier.fillMaxSize()) {
        if (state.isSyncing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.isFailed) {
            LoadFailedHint()
            return@Column
        }
        // A spinner like every other list while loading, not an empty page (the bar above only shows a sync).
        if (state.isLoading && !state.isSyncing) {
            LoadingIndicator()
            return@Column
        }
        if (state.isEmpty) {
            if (state.isSyncing || state.isScanning) {
                EmptyHint(stringResource(R.string.library_syncing))
            } else {
                EmptyAreaHint(SpokenMode.MUSIC, stringResource(R.string.library_empty), stringResource(R.string.home_setup_server), onAddServer)
            }
            return@Column
        }
        val listState = rememberLazyListState()
        ScrollToTopEffect(listState)
        val atTop by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 } }
        val hasQueue = queue != null && queue.entries.isNotEmpty()
        val hasRecap = recap != null
        // If the "Queue" row or the year review is added while the list is at the top, it should be visible; otherwise the list would
        // keep the previous top section anchored and the new row would sit invisibly above it. "At the top" refers to the state
        // before insertion; in the effect the list has already shifted to the previous section.
        val wasAtTop = atTop
        LaunchedEffect(hasQueue, hasRecap) { if ((hasQueue || hasRecap) && wasAtTop) listState.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(vertical = 6.dp)) {
            recapCard(recap, onOpenRecap)
            if (hasQueue) queueSection(queue)
            albumSection("added", R.string.home_recently_added, state.recentlyAdded, onAlbumClick, playingAlbumId, onPlayAlbum, frontRow = true)
            albumSection("rediscover", R.string.home_rediscover, state.rediscover, onAlbumClick, playingAlbumId, onPlayAlbum)
            albumSection("played", R.string.home_recently_played, state.recentlyPlayed, onAlbumClick, playingAlbumId, onPlayAlbum, frontRow = true)
            albumSection("most", R.string.home_most_played, state.mostPlayed, onAlbumClick, playingAlbumId, onPlayAlbum, frontRow = true)
            if (state.randomArtists.isNotEmpty()) {
                item(key = "artists") {
                    Shelf(stringResource(R.string.home_random_artists)) {
                        val rowState = rememberLazyListState()
                        LazyRow(
                            state = rowState,
                            modifier = Modifier.keepHorizontalScroll(rowState),
                            contentPadding = PaddingValues(horizontal = ShelfInset - CardInset),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(state.randomArtists, key = { it.id }) { artist ->
                                ArtistCard(artist = artist, onClick = { onArtistClick(artist.id) })
                            }
                        }
                    }
                }
            }
            albumSection("random", R.string.home_random_albums, state.randomAlbums, onAlbumClick, playingAlbumId, onPlayAlbum)
        }
    }
}

/**
 * Like "Continue listening" for podcasts: header with the queue icon on the right, below it the current title
 * and the following ones. When a title is finished, it dissolves and the row moves up.
 */
private fun LazyListScope.queueSection(queue: QueueRowState) {
    item(key = "queue") {
        Shelf(
            stringResource(R.string.player_queue),
            action = queue.onOpen?.let { open ->
                {
                    IconButton(onClick = open) {
                        Icon(painterResource(DesignR.drawable.ic_list), contentDescription = stringResource(R.string.player_open_queue))
                    }
                }
            },
        ) {
            val row = rememberFrontRow(queue.entries, AwayFromStart.GLIDE) { it.index.toLong() }
            LazyRow(
                state = row.state,
                modifier = Modifier.keepHorizontalScroll(row.state),
                contentPadding = PaddingValues(horizontal = ShelfInset - CardInset),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(row.items, key = { it.index }) { item ->
                    val current = item.index == queue.currentIndex
                    QueueCard(
                        entry = item.entry,
                        onClick = { queue.onItemClick(item.index) },
                        modifier = Modifier.width(144.dp).rowItemAnimation(this),
                        playing = current && queue.isPlaying,
                        isCurrent = current,
                    )
                }
            }
        }
    }
}

/** Inner padding of the album, artist and queue tiles; the rows subtract it from the shelf padding. */
private val CardInset = 4.dp

/** Tile of a queue title like an album tile; the current one carries the play/pause button. */
@Composable
private fun QueueCard(entry: QueueEntry, onClick: () -> Unit, modifier: Modifier, playing: Boolean, isCurrent: Boolean) {
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        Box {
            AlbumArt(albumId = entry.albumId, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
            if (isCurrent) PlayPauseButton(playing, onClick, Modifier.align(Alignment.BottomEnd).padding(6.dp), title = entry.title)
        }
        Spacer(Modifier.height(8.dp))
        Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            entry.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Section with a header and a horizontally scrolling album row; empty lists are omitted. With [frontRow] new entries
 * appear at the front ([rememberFrontRow]): otherwise the lazy row would hold on to the previous first album, and an album
 * found by a sync would lie invisibly outside on the left until the app is restarted.
 */
private fun LazyListScope.albumSection(
    key: String,
    @StringRes title: Int,
    albums: List<Album>,
    onAlbumClick: (Long) -> Unit,
    playingAlbumId: Long?,
    onPlayAlbum: ((Long) -> Unit)?,
    frontRow: Boolean = false,
) {
    if (albums.isEmpty()) return
    item(key = key) {
        Shelf(stringResource(title)) {
            val (rowState, shown) = if (frontRow) {
                rememberFrontRow(albums) { it.id }.let { it.state to it.items }
            } else {
                rememberLazyListState() to albums
            }
            LazyRow(
                state = rowState,
                modifier = Modifier.keepHorizontalScroll(rowState),
                contentPadding = PaddingValues(horizontal = ShelfInset - CardInset),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shown, key = { it.id }) { album ->
                    AlbumCard(
                        album = album,
                        onClick = { onAlbumClick(album.id) },
                        modifier = if (frontRow) Modifier.rowItemAnimation(this) else Modifier,
                        width = 144.dp,
                        onPlay = onPlayAlbum?.let { play -> { play(album.id) } },
                        playing = album.id == playingAlbumId,
                        contentPadding = CardInset,
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HomeContentPreview() {
    EarLoftTheme {
        HomeContent(
            state = HomeUiState(
                recentlyAdded = List(4) { PreviewAlbum.copy(id = it.toLong()) },
                rediscover = List(4) { PreviewAlbum.copy(id = 10L + it) },
                recentlyPlayed = List(4) { PreviewAlbum.copy(id = 20L + it) },
                randomArtists = List(4) { Artist(id = it.toLong(), name = "A Band", albumCount = 2) },
                randomAlbums = List(4) { PreviewAlbum.copy(id = 30L + it) },
                isLoading = false,
            ),
            onAlbumClick = {},
            onArtistClick = {},
            onAddServer = {},
            queue = QueueRowState(
                entries = List(3) { UpNext(it, QueueEntry(songId = it.toLong(), title = "A Track", artist = "A Band", albumId = null)) },
                currentIndex = 0,
                isPlaying = true,
                onItemClick = {},
                onOpen = {},
            ),
        )
    }
}
