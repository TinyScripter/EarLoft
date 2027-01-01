package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import de.kleinabersmart.earloft.wear.R

/**
 * The watch's music menu: shuffle all, albums, artists, favorites and playlists. Favorites are grayed out as long as they
 * are not on the watch; a tap then says how they get there.
 */
@Composable
fun MusicScreen(
    onShuffled: () -> Unit,
    onAlbumsClick: () -> Unit,
    onArtistsClick: () -> Unit,
    onFavoritesClick: (playlistId: Long) -> Unit,
    onPlaylistsClick: () -> Unit,
    viewModel: MusicViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val favorites = state.favoritesPlaylistId
    var explainFavorites by remember { mutableStateOf(false) }
    ExplanationDialog(
        visible = explainFavorites,
        title = stringResource(R.string.list_favorites),
        text = stringResource(R.string.list_favorites_missing),
        onDismiss = { explainFavorites = false },
    )
    MusicContent(
        canShuffleAll = state.canShuffleAll,
        hasFavorites = favorites != null,
        onShuffleAll = { viewModel.shuffleAll(onShuffled) },
        onAlbumsClick = onAlbumsClick,
        onArtistsClick = onArtistsClick,
        onFavoritesClick = { if (favorites != null) onFavoritesClick(favorites) else explainFavorites = true },
        onPlaylistsClick = onPlaylistsClick,
    )
}

/**
 * The phone's music menu ("Phone" section, Wear concept 17): structured like the watch's, but with everything the phone has.
 * "Favorites" leads to the songs ([onFavoriteSongsClick]) or, if the phone has also favorited albums or artists, to the
 * submenu ([onFavoritesMenuClick]).
 */
@Composable
fun PhoneMusicScreen(
    onShuffled: () -> Unit,
    onAlbumsClick: () -> Unit,
    onArtistsClick: () -> Unit,
    onFavoriteSongsClick: () -> Unit,
    onFavoritesMenuClick: () -> Unit,
    onPlaylistsClick: () -> Unit,
    viewModel: PhoneMusicViewModel = hiltViewModel(),
) {
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val canShuffleAll by viewModel.canShuffleAll.collectAsStateWithLifecycle()
    var failed by remember { mutableStateOf<Int?>(null) }
    PlayFailedDialog(failed, onDismiss = { failed = null })
    MusicContent(
        canShuffleAll = canShuffleAll,
        hasFavorites = true,
        onShuffleAll = { viewModel.shuffleAll(onShuffled, onFailed = { failed = R.string.remote_unreachable }) },
        onAlbumsClick = onAlbumsClick,
        onArtistsClick = onArtistsClick,
        onFavoritesClick = if (favorites.any) onFavoritesMenuClick else onFavoriteSongsClick,
        onPlaylistsClick = onPlaylistsClick,
    )
}

/**
 * The phone's favorites: songs, plus albums and artists if there are any, and "Download" for all favorites (songs and
 * favorite albums, like the selection on the phone; Review V17).
 */
@Composable
fun PhoneFavoritesScreen(
    onSongsClick: () -> Unit,
    onAlbumsClick: () -> Unit,
    onArtistsClick: () -> Unit,
    viewModel: PhoneFavoritesViewModel = hiltViewModel(),
) {
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val onWatch by viewModel.onWatch.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf(false) }
    RemoveConfirmDialog(
        visible = confirmRemove,
        name = stringResource(R.string.list_favorites),
        onConfirm = {
            confirmRemove = false
            viewModel.setOnWatch(false)
        },
        onDismiss = { confirmRemove = false },
    )
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            header(R.string.list_favorites, transformationSpec)
            action(R.string.list_songs, transformationSpec, onClick = onSongsClick)
            if (favorites.albums) action(R.string.list_albums, transformationSpec, onClick = onAlbumsClick)
            if (favorites.artists) action(R.string.list_artists, transformationSpec, onClick = onArtistsClick)
            onWatch?.let { onWatchButton(it, { viewModel.setOnWatch(true) }, { confirmRemove = true }, transformationSpec) }
        }
    }
}

@Composable
private fun MusicContent(
    canShuffleAll: Boolean,
    hasFavorites: Boolean,
    onShuffleAll: () -> Unit,
    onAlbumsClick: () -> Unit,
    onArtistsClick: () -> Unit,
    onFavoritesClick: () -> Unit,
    onPlaylistsClick: () -> Unit,
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            header(R.string.list_music, transformationSpec)
            if (canShuffleAll) action(R.string.start_shuffle_all, transformationSpec, iconRes = R.drawable.ic_shuffle, highlighted = true, onClick = onShuffleAll)
            action(R.string.list_albums, transformationSpec, onClick = onAlbumsClick)
            action(R.string.list_artists, transformationSpec, onClick = onArtistsClick)
            action(R.string.list_favorites, transformationSpec, muted = !hasFavorites, onClick = onFavoritesClick)
            action(R.string.list_playlists, transformationSpec, onClick = onPlaylistsClick)
        }
    }
}

@WearPreviewDevices
@Composable
private fun MusicPreview() {
    MaterialTheme {
        MusicContent(
            canShuffleAll = true,
            hasFavorites = false,
            onShuffleAll = {},
            onAlbumsClick = {},
            onArtistsClick = {},
            onFavoritesClick = {},
            onPlaylistsClick = {},
        )
    }
}
