package de.kleinabersmart.earloft.ui.library

import de.kleinabersmart.earloft.ui.components.artistLabel
import de.kleinabersmart.earloft.ui.playlists.PlaylistRowMenu
import de.kleinabersmart.earloft.ui.components.ScrollToTopEffect
import de.kleinabersmart.earloft.ui.spoken.ShowStartOnNewFront
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.ui.components.MixButton
import de.kleinabersmart.earloft.navigation.LocalCoverOrigin
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import de.kleinabersmart.earloft.core.model.Genre
import kotlin.math.roundToInt
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.common.sortKey
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.AlbumSort
import de.kleinabersmart.earloft.core.model.ArtistSort
import de.kleinabersmart.earloft.core.model.SongSort
import de.kleinabersmart.earloft.ui.components.HeaderAction
import de.kleinabersmart.earloft.ui.components.SortButton
import androidx.compose.foundation.layout.Row
import de.kleinabersmart.earloft.core.model.Artist
import de.kleinabersmart.earloft.core.model.Playlist
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.ui.components.AlbumCard
import de.kleinabersmart.earloft.ui.components.GridTilePadding
import de.kleinabersmart.earloft.ui.components.gridTile
import de.kleinabersmart.earloft.ui.components.ArtistAvatar
import de.kleinabersmart.earloft.ui.components.LoadableList
import de.kleinabersmart.earloft.ui.components.EmptyMusicHint
import de.kleinabersmart.earloft.ui.components.LazyGridFastScroller
import de.kleinabersmart.earloft.ui.components.PinnableHeaderBox
import de.kleinabersmart.earloft.ui.components.gridContentPadding
import de.kleinabersmart.earloft.ui.components.LazyListFastScroller
import de.kleinabersmart.earloft.ui.components.foldedLetterOf
import de.kleinabersmart.earloft.ui.components.SongActions
import de.kleinabersmart.earloft.ui.components.SongListItem
import de.kleinabersmart.earloft.core.common.foldedSortKey
import de.kleinabersmart.earloft.ui.playlists.PlaylistIcon
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistIcon
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistItem
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistListViewModel
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistRowMenu
import de.kleinabersmart.earloft.ui.playlists.smartPlaylistSubtitle
import de.kleinabersmart.earloft.ui.playlists.PlaylistNameDialog
import de.kleinabersmart.earloft.ui.playlists.playlistLocation
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.ui.layout.LayoutList
import de.kleinabersmart.earloft.ui.layout.LocalAreaLayouts
import de.kleinabersmart.earloft.ui.layout.LocalCustomizeLayout
import de.kleinabersmart.earloft.ui.layout.MusicTab
import de.kleinabersmart.earloft.ui.layout.customizeOnLongPress
import de.kleinabersmart.earloft.ui.layout.pageKey
import de.kleinabersmart.earloft.ui.layout.rememberTabPagerState
import de.kleinabersmart.earloft.ui.player.ShowMiniPlayerOnPageChange
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.valueOrNull
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.groupedItemsIndexed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onAlbumClick: (Long) -> Unit,
    onArtistClick: (Long) -> Unit,
    onGenreClick: (String) -> Unit,
    genreRequests: GenreRequests,
    onYearReviewClick: (Int) -> Unit,
    onFavoritesClick: () -> Unit,
    onPlaylistClick: (Long) -> Unit,
    onSmartPlaylistClick: (Long) -> Unit,
    onEditSmartPlaylist: (Long?) -> Unit,
    onAddServer: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val albumsOfDecades by viewModel.albumsOfDecades.collectAsStateWithLifecycle()
    val albumsOfGenres by viewModel.albumsOfGenres.collectAsStateWithLifecycle()
    // `null` while loading: then the filter isn't known yet, and the reset key stays `null` too (no reset, review4 T57).
    val knownDecades by viewModel.selectedDecades.collectAsStateWithLifecycle()
    val knownGenres by viewModel.selectedGenres.collectAsStateWithLifecycle()
    val selectedDecades = knownDecades.orEmpty()
    val selectedGenres = knownGenres.orEmpty()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val artistsShown by viewModel.artistsShown.collectAsStateWithLifecycle()
    val favoriteAlbumIds by viewModel.favoriteAlbumIds.collectAsStateWithLifecycle()
    val favoriteArtistIds by viewModel.favoriteArtistIds.collectAsStateWithLifecycle()
    val favoritesOnly by viewModel.favoritesOnly.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val songsShown by viewModel.songsShown.collectAsStateWithLifecycle()
    val genres by viewModel.genres.collectAsStateWithLifecycle()
    val decades by viewModel.decades.collectAsStateWithLifecycle()
    val albumSort by viewModel.albumSort.collectAsStateWithLifecycle()
    val artistSort by viewModel.artistSort.collectAsStateWithLifecycle()
    val songSort by viewModel.songSort.collectAsStateWithLifecycle()
    val favoriteCount by viewModel.favoriteCount.collectAsStateWithLifecycle()
    // The "Favorites" chip comes first as soon as there is something to show, and stays as long as it is on.
    val favoritesChip: (FavoritesChip, Set<Long>) -> FavoritesChipState? = { chip, ids ->
        val on = chip in favoritesOnly
        if (ids.isEmpty() && !on) null else FavoritesChipState(on) { viewModel.toggleFavoritesOnly(chip) }
    }
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val layout = LocalAreaLayouts.current[LayoutList.MusicLibrary]
    // "Open genre" shows the "Genres" tab even if the user has hidden it, until the library is left from another tab.
    var genresForOnce by rememberSaveable { mutableStateOf(false) }
    val tabs = layout.visibleWith(MusicTab.GENRES.takeIf { genresForOnce })
    // Tabs and pages share the pager state: tapping and swiping lead to the same result.
    val pagerState = rememberTabPagerState(tabs)
    LaunchedEffect(Unit) {
        // Not while another genre waits to be shown: taking the tab away would cancel its request below.
        if (genreRequests.pending == null && tabs.getOrNull(pagerState.currentPage) != MusicTab.GENRES) genresForOnce = false
    }
    val scope = rememberCoroutineScope()
    // Without music: the ways to a source, below them the way to hide the area.
    val empty: @Composable () -> Unit = { EmptyMusicHint(onAddServer) }

    // The sort of the shown tab sits in the app header left of the magnifier; genres show albums, hence their sort.
    HeaderAction {
        when (tabs.getOrNull(pagerState.targetPage)) {
            MusicTab.ALBUMS, MusicTab.GENRES -> {
                AlbumViewButton()
                SortButton(albumSort, AlbumSort.entries, { stringResource(it.label) }, viewModel::setAlbumSort)
            }
            MusicTab.ARTISTS -> SortButton(artistSort, ArtistSort.entries, { stringResource(it.label) }, viewModel::setArtistSort)
            MusicTab.SONGS -> SortButton(songSort, SongSort.entries, { stringResource(it.label) }, viewModel::setSongSort)
            MusicTab.PLAYLISTS, MusicTab.STATS, null -> {}
        }
    }

    ShowMiniPlayerOnPageChange(pagerState.currentPage)

    // "Open genre" from statistics, year review or search: the "Genres" tab with only this genre.
    val requestedGenre = genreRequests.pending
    // Its chip scrolls into view once shown: it may lie far to the right.
    var revealGenre by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedGenre, tabs) {
        val name = requestedGenre ?: return@LaunchedEffect
        val page = tabs.indexOf(MusicTab.GENRES)
        if (page < 0) {
            // Hidden: the effect runs again with the tab.
            genresForOnce = true
            return@LaunchedEffect
        }
        viewModel.showOnlyGenre(name)
        revealGenre = Genre.key(name)
        // Handled only afterwards: the request is this effect's key, clearing it first cancelled the scroll.
        try {
            pagerState.animateScrollToPage(page)
        } finally {
            genreRequests.handled(name)
        }
    }

    Column(modifier.fillMaxSize()) {
        if (tabs.size > 1) LibraryTabRow(
            labels = tabs.map { stringResource(it.label) },
            selected = pagerState.currentPage,
            onCustomize = LocalCustomizeLayout.current,
            onSelect = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
        )
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            key = tabs::pageKey,
            // An empty tab says so at the top, as on Home.
            verticalAlignment = Alignment.Top,
        ) { page ->
            when (tabs.getOrNull(page)) {
                // Empty means: no albums at all. If the selection leaves nothing, the chips stay so they can be cleared.
                // The header row is always there (empty if need be): if it only appeared with the first favorite, the grid would
                // keep the first tile anchored and push the chips out of view at the top.
                MusicTab.ALBUMS -> LoadableList(albums, empty) { all ->
                    val shown = albumsOfDecades.shownOr(all)
                    if (shown == null) {
                        LoadingIndicator()
                        return@LoadableList
                    }
                    val favorites = favoritesChip(FavoritesChip.ALBUMS, favoriteAlbumIds)
                    AlbumBrowser(
                        albums = shown,
                        onAlbumClick = onAlbumClick,
                        sort = albumSort,
                        pinHeader = true,
                        resetKey = knownDecades?.let { Triple(albumSort, it, FavoritesChip.ALBUMS in favoritesOnly) },
                        header = {
                            if (decades.isNotEmpty() || favorites != null) {
                                FilterHeader(
                                    chips = {
                                        ToggleChips(
                                            decades,
                                            { decade -> decade.startYear in selectedDecades },
                                            { decade -> decadeLabel(decade.startYear) },
                                            onToggle = { viewModel.toggleDecade(it.startYear) },
                                            favorites = favorites,
                                        )
                                    },
                                    filtered = selectedDecades.isNotEmpty() || FavoritesChip.ALBUMS in favoritesOnly,
                                    nothingShown = shown.isEmpty(),
                                    onPlay = { shuffle -> viewModel.playAlbums(shown, shuffle) },
                                )
                            }
                        },
                    )
                }
                MusicTab.ARTISTS -> LoadableList(artists, empty) { all ->
                    val shown = artistsShown.shownOr(all)
                    if (shown == null) {
                        LoadingIndicator()
                        return@LoadableList
                    }
                    val favorites = favoritesChip(FavoritesChip.ARTISTS, favoriteArtistIds)
                    ArtistGrid(
                        artists = shown,
                        onArtistClick = onArtistClick,
                        byName = artistSort == ArtistSort.NAME,
                        pinHeader = true,
                        resetKey = artistSort to (FavoritesChip.ARTISTS in favoritesOnly),
                        header = {
                            favorites?.let {
                                FilterHeader(
                                    chips = { ToggleChips(emptyList<Unit>(), { false }, { "" }, onToggle = {}, favorites = it) },
                                    filtered = it.selected,
                                    nothingShown = shown.isEmpty(),
                                    onPlay = { shuffle -> viewModel.playArtists(shown, shuffle) },
                                )
                            }
                        },
                    )
                }
                MusicTab.SONGS -> LoadableList(songs, empty) { all ->
                    // The "Favorites" chip as on albums and artists (the song itself carries whether it is a favorite).
                    val favorites = favoritesChip(FavoritesChip.SONGS, if (favoriteCount > 0) setOf(0L) else emptySet())
                    val shown = songsShown.shownOr(all)
                    if (shown == null) {
                        LoadingIndicator()
                        return@LoadableList
                    }
                    SongList(
                        songs = shown,
                        onSongClick = viewModel::playSongs,
                        onShuffle = viewModel::shuffleSongs,
                        actions = viewModel,
                        scrollLabel = songSort.scrollLabel(),
                        resetKey = songSort to (FavoritesChip.SONGS in favoritesOnly),
                        // Always there (empty without favorites), like the albums' header: if it only appeared with the first
                        // favorite, the list would keep its first row anchored and the chip would sit out of view above.
                        header = {
                            favorites?.let { chip -> ToggleChips(emptyList<Unit>(), { false }, { "" }, onToggle = {}, favorites = chip) }
                        },
                    )
                }
                MusicTab.GENRES -> LoadableList(
                    genres,
                    // Music without genre tags: a dedicated hint; with no music at all, like the other tabs. While the songs
                    // are still loading, both are open (review D36).
                    empty = {
                        when {
                            songs == LoadState.Loading -> LoadingIndicator()
                            songs.valueOrNull.isNullOrEmpty() -> empty()
                            else -> EmptyHint(stringResource(R.string.genres_empty))
                        }
                    },
                ) { genreList ->
                    LoadableList(albums, empty) { all ->
                        val shown = albumsOfGenres.shownOr(all)
                        if (shown == null) {
                            LoadingIndicator()
                            return@LoadableList
                        }
                        // A single genre: the mix of that genre too.
                        val singleGenre = selectedGenres.singleOrNull()?.let { key -> genreList.firstOrNull { it.key == key } }
                        AlbumBrowser(
                            albums = shown,
                            onAlbumClick = onAlbumClick,
                            sort = albumSort,
                            pinHeader = true,
                            resetKey = knownGenres?.let { Triple(albumSort, it, FavoritesChip.GENRES in favoritesOnly) },
                            header = {
                                FilterHeader(
                                    mix = singleGenre?.let { MixSeed.Genre(it.name) },
                                    chips = {
                                        ToggleChips(
                                            genreList,
                                            { genre -> genre.key in selectedGenres },
                                            { genre -> genre.name },
                                            onToggle = viewModel::toggleGenre,
                                            favorites = favoritesChip(FavoritesChip.GENRES, favoriteAlbumIds),
                                            reveal = { genre -> genre.key == revealGenre },
                                            onRevealed = { revealGenre = null },
                                        )
                                    },
                                    filtered = selectedGenres.isNotEmpty() || FavoritesChip.GENRES in favoritesOnly,
                                    nothingShown = shown.isEmpty(),
                                    onPlay = { shuffle -> viewModel.playGenreAlbums(shown, shuffle) },
                                )
                            },
                        )
                    }
                }
                MusicTab.PLAYLISTS -> PlaylistList(
                    favoriteCount = favoriteCount,
                    favoriteAlbumCount = favoriteAlbumIds.size,
                    favoriteArtistCount = favoriteArtistIds.size,
                    // "New playlist" and "Favorites" are always there; the user's own playlists appear as soon as they are loaded.
                    playlists = playlists.valueOrNull.orEmpty(),
                    servers = servers,
                    onFavoritesClick = onFavoritesClick,
                    onPlaylistClick = onPlaylistClick,
                    onSmartPlaylistClick = onSmartPlaylistClick,
                    onEditSmartPlaylist = onEditSmartPlaylist,
                    onCreate = { name, serverSourceId -> viewModel.createPlaylist(name, serverSourceId, onPlaylistClick) },
                )
                MusicTab.STATS -> MusicStatsScreen(onAlbumClick, onArtistClick, onGenreClick, onYearReviewClick)
                null -> Unit
            }
        }
    }
}

/**
 * The filtered list; `null` while the filter is not known yet: showing [all] then made the grid lose its place, and "Play" in the
 * filter header played everything (review6 X71). [all] if filtering failed.
 */
private fun <T> LoadState<List<T>>.shownOr(all: List<T>): List<T>? = when (this) {
    is LoadState.Ready -> value
    LoadState.Loading -> null
    else -> all
}

@Composable
private fun PlaylistList(
    favoriteCount: Int,
    favoriteAlbumCount: Int,
    favoriteArtistCount: Int,
    playlists: List<Playlist>,
    servers: List<ServerInfo>?,
    onFavoritesClick: () -> Unit,
    onPlaylistClick: (Long) -> Unit,
    onSmartPlaylistClick: (Long) -> Unit,
    onEditSmartPlaylist: (Long?) -> Unit,
    onCreate: (name: String, serverSourceId: String?) -> Unit,
    smartViewModel: SmartPlaylistListViewModel = hiltViewModel(),
) {
    val smartPlaylists by smartViewModel.playlists.collectAsStateWithLifecycle()
    // Fixed and dynamic playlists in one alphabetical list (concept `music_additions.md` 1.5).
    val entries = remember(playlists, smartPlaylists) {
        (playlists.map { it.name to it } + smartPlaylists.map { it.playlist.name to it }).sortedBy { it.first.foldedSortKey() }
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating && servers != null) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_new),
            confirmLabel = stringResource(R.string.playlist_create),
            servers = servers,
            onConfirm = { name, serverSourceId ->
                creating = false
                onCreate(name, serverSourceId)
            },
            onDismiss = { creating = false },
        )
    }

    val state = rememberLazyListState()
    ScrollToTopEffect(state)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(vertical = 8.dp)) {
            group("playlists") {
                row("new") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.playlist_new)) },
                        leadingContent = {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(painterResource(DesignR.drawable.ic_add), contentDescription = null)
                            }
                        },
                        modifier = Modifier.clickable { creating = true },
                    )
                }
                row("new-smart") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.smart_playlist_new)) },
                        leadingContent = {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(painterResource(DesignR.drawable.ic_auto_awesome), contentDescription = null)
                            }
                        },
                        modifier = Modifier.clickable { onEditSmartPlaylist(null) },
                    )
                }
                row("favorites") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.favorites_title)) },
                        supportingContent = {
                            // Songs always, albums and artists only if there are any.
                            val parts = listOfNotNull(
                                pluralStringResource(R.plurals.song_count, favoriteCount, favoriteCount),
                                favoriteAlbumCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.album_count, it, it) },
                                favoriteArtistCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.artist_count, it, it) },
                            )
                            Text(parts.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingContent = {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    painterResource(DesignR.drawable.ic_favorite),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        modifier = Modifier.clickable(onClick = onFavoritesClick),
                    )
                }
                entries.forEach { (_, entry) ->
                    when (entry) {
                        is Playlist -> row(entry.id) {
                            var menu by rememberSaveable { mutableStateOf(false) }
                            Box {
                                ListItem(
                                    headlineContent = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    supportingContent = {
                                        val songs = pluralStringResource(R.plurals.song_count, entry.songCount, entry.songCount)
                                        Text("$songs · ${playlistLocation(entry.serverName)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    },
                                    leadingContent = { PlaylistIcon() },
                                    // Long press opens the menu, as on albums and artists.
                                    modifier = Modifier.combinedClickable(
                                        onClick = { onPlaylistClick(entry.id) },
                                        onLongClickLabel = stringResource(R.string.action_more),
                                        onLongClick = { menu = true },
                                    ),
                                )
                                if (menu) PlaylistRowMenu(entry, onDismiss = { menu = false })
                            }
                        }
                        is SmartPlaylistItem -> row("smart-${entry.playlist.id}") {
                            var menu by rememberSaveable { mutableStateOf(false) }
                            Box {
                                ListItem(
                                    headlineContent = { Text(entry.playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    supportingContent = { Text(smartPlaylistSubtitle(entry.summary), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingContent = { SmartPlaylistIcon() },
                                    modifier = Modifier.combinedClickable(
                                        onClick = { onSmartPlaylistClick(entry.playlist.id) },
                                        onLongClickLabel = stringResource(R.string.action_more),
                                        onLongClick = { menu = true },
                                    ),
                                )
                                if (menu) {
                                    SmartPlaylistRowMenu(
                                        entry.playlist,
                                        onEdit = { onEditSmartPlaylist(entry.playlist.id) },
                                        onDismiss = { menu = false },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // The first three rows are "New playlist", "New dynamic playlist" and "Favorites".
        LazyListFastScroller(state, labelAt = { index -> foldedLetterOf(entries.getOrNull((index - 3).coerceAtLeast(0))?.first.orEmpty()) })
    }
}

/**
 * The six tabs of the music library (also the tabs of the podcast library). All tabs share one font size: the largest with
 * which the longest label fits its tab, with less padding than `Tab(text = …)` (16 dp per side) so "Playlists" fits even on
 * narrow phones. If that got smaller than [MinTabFontSize] (large font, long words), the row keeps the full size and can be
 * swiped sideways instead. A long press on a tab opens the page for customizing the library ([onCustomize]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryTabRow(labels: List<String>, selected: Int, onCustomize: (() -> Unit)? = null, onSelect: (Int) -> Unit) {
    val style = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val widest = remember(labels, style, measurer) { labels.maxOfOrNull { measurer.measure(it, style, maxLines = 1).size.width } ?: 0 }
    val padding = with(LocalDensity.current) { (TabLabelPadding * 2).roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth / labels.size.coerceAtLeast(1) - padding
        val scale = if (widest == 0) 1f else (room * TAB_FIT_MARGIN / widest).coerceAtMost(1f)
        val fits = style.fontSize.value * scale >= MinTabFontSize.value
        val tabs: @Composable () -> Unit = {
            labels.forEachIndexed { index, label ->
                Tab(
                    selected = selected == index,
                    onClick = { onSelect(index) },
                    modifier = Modifier.customizeOnLongPress(onCustomize),
                    // Compose would give all tabs the accent color; only the line below would show the selected one.
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    if (fits) TabLabel(label, style.fontSize * scale, TabLabelPadding) else TabLabel(label, style.fontSize, ScrollingTabLabelPadding)
                }
            }
        }
        if (fits) {
            PrimaryTabRow(selectedTabIndex = selected, tabs = tabs)
        } else {
            PrimaryScrollableTabRow(selectedTabIndex = selected, edgePadding = 0.dp, tabs = tabs)
        }
    }
}

@Composable
private fun TabLabel(text: String, fontSize: TextUnit, padding: androidx.compose.ui.unit.Dp) {
    Box(Modifier.height(48.dp).padding(horizontal = padding), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontSize = fontSize,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val TabLabelPadding = 4.dp
private val ScrollingTabLabelPadding = 12.dp

/** Below this size (scaled with the system font size) the tabs scroll instead of shrinking further. */
private val MinTabFontSize = 11.sp

/** Part of a tab's width the measured label may take: leaves room for rounding. */
private const val TAB_FIT_MARGIN = 0.97f

/** The "Favorites" chip in front of the other chips of a row. */
private class FavoritesChipState(val selected: Boolean, val onToggle: () -> Unit)

/**
 * A row of toggle chips (several at once), e.g. decades or genres above the albums; with [favorites]
 * the "Favorites" chip in front. If it doesn't fit the width, it can be swiped sideways.
 */
@Composable
private fun <T> ToggleChips(
    items: List<T>,
    selected: (T) -> Boolean,
    label: @Composable (T) -> String,
    onToggle: (T) -> Unit,
    favorites: FavoritesChipState? = null,
    /** The chip to scroll into view (a genre opened from elsewhere); [onRevealed] once done. */
    reveal: (T) -> Boolean = { false },
    onRevealed: () -> Unit = {},
) {
    val chipScroll = rememberScrollState()
    var revealAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(revealAt) {
        val x = revealAt ?: return@LaunchedEffect
        chipScroll.animateScrollTo(x)
        revealAt = null
        onRevealed()
    }
    // A selection kept from last time may lie far to the right, out of sight: the row shows it once, until a chip is tapped.
    var showSelected by remember { mutableStateOf(true) }
    var selectedAt by remember { mutableStateOf<IntRange?>(null) }
    LaunchedEffect(selectedAt) {
        val chip = selectedAt ?: return@LaunchedEffect
        showSelected = false
        val visible = chipScroll.value..chipScroll.value + chipScroll.viewportSize
        if (chip.first !in visible || chip.last !in visible) chipScroll.scrollTo((chip.first - chipScroll.viewportSize / 4).coerceAtLeast(0))
    }
    val firstSelected = if (showSelected) items.firstOrNull(selected) else null
    Row(
        Modifier.keepHorizontalScroll(chipScroll).horizontalScroll(chipScroll).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        favorites?.let { chip ->
            FilterChip(
                selected = chip.selected,
                onClick = chip.onToggle,
                label = { Text(stringResource(R.string.favorites_title)) },
                leadingIcon = {
                    Icon(
                        painterResource(if (chip.selected) DesignR.drawable.ic_favorite else DesignR.drawable.ic_favorite_border),
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                },
            )
        }
        items.forEach { item ->
            val placed = when {
                reveal(item) -> Modifier.onPlaced { revealAt = it.positionInParent().x.roundToInt() }
                item == firstSelected -> Modifier.onPlaced {
                    val x = it.positionInParent().x.roundToInt()
                    selectedAt = x..x + it.size.width
                }
                else -> Modifier
            }
            FilterChip(
                selected = selected(item),
                onClick = {
                    showSelected = false
                    onToggle(item)
                },
                label = { Text(label(item)) },
                modifier = placed,
            )
        }
    }
}

/**
 * Chip row above albums or artists; if something is selected ([filtered]), below it "Play" and "Shuffle" for the shown
 * entries (with [mix] also "Start mix"), or a hint if the selection leaves nothing ([nothingShown]).
 */
@Composable
private fun FilterHeader(
    chips: @Composable () -> Unit,
    filtered: Boolean,
    nothingShown: Boolean,
    onPlay: (shuffle: Boolean) -> Unit,
    mix: MixSeed? = null,
) {
    Column {
        chips()
        when {
            nothingShown -> Text(
                stringResource(R.string.library_filter_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
            )
            filtered -> PlayShuffleRow(
                onPlay = { onPlay(false) },
                onShuffle = { onPlay(true) },
                modifier = Modifier.padding(top = 4.dp),
                trailing = { mix?.let { MixButton(it) } },
            )
        }
    }
}

/** "80s", from 2000 on "2000s" (decades before 1910 also with the full year). */
@Composable
internal fun decadeLabel(startYear: Int): String =
    stringResource(R.string.decade, if (startYear in 1910..1999) startYear - 1900 else startYear)

private val AlbumSort.label: Int
    get() = when (this) {
        AlbumSort.TITLE -> R.string.sort_title
        AlbumSort.ARTIST -> R.string.sort_artist
        AlbumSort.YEAR -> R.string.sort_year
        AlbumSort.RECENTLY_ADDED -> R.string.sort_recently_added
        AlbumSort.RECENTLY_PLAYED -> R.string.sort_recently_played
        AlbumSort.COLOR -> R.string.sort_color
    }

private val ArtistSort.label: Int
    get() = when (this) {
        ArtistSort.NAME -> R.string.sort_name
        ArtistSort.ALBUM_COUNT -> R.string.sort_album_count
    }

private val SongSort.label: Int
    get() = when (this) {
        SongSort.TITLE -> R.string.sort_title
        SongSort.ARTIST -> R.string.sort_artist
        SongSort.ALBUM -> R.string.sort_album
        SongSort.RECENTLY_ADDED -> R.string.sort_recently_added
    }

private fun SongSort.scrollLabel(): ((Song) -> String)? = when (this) {
    SongSort.TITLE -> { song -> foldedLetterOf(song.title) }
    SongSort.ARTIST -> { song -> foldedLetterOf(song.artist.sortKey()) }
    SongSort.ALBUM -> { song -> foldedLetterOf(song.albumTitle.sortKey()) }
    SongSort.RECENTLY_ADDED -> null
}

/** Album tiles with a play button for a grid; [keyPrefix] separates several groups of the same albums in one grid. */
fun LazyGridScope.albumTiles(
    albums: List<Album>,
    onAlbumClick: (Long) -> Unit,
    playingAlbumId: Long?,
    onPlay: (Long) -> Unit,
    keyPrefix: String = "",
) {
    items(albums, key = { "$keyPrefix${it.id}" }) { album ->
        // The group also tells apart the covers that fly back from the album page.
        CompositionLocalProvider(LocalCoverOrigin provides LocalCoverOrigin.current + keyPrefix) {
            AlbumCard(
                album = album,
                onClick = { onAlbumClick(album.id) },
                modifier = Modifier.gridTile(MaterialTheme.colorScheme.surfaceContainer),
                onPlay = { onPlay(album.id) },
                playing = album.id == playingAlbumId,
                contentPadding = GridTilePadding,
            )
        }
    }
}

/** An entry spanning the full width of a grid. */
fun LazyGridScope.fullWidthItem(key: Any, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

/**
 * Artists as a grid, as wide as the album tiles (two per row on a phone), structured like the book authors: image, below it
 * name and album count.
 */
@Composable
internal fun ArtistGrid(
    artists: List<Artist>,
    onArtistClick: (Long) -> Unit,
    /** Sorted by name: the fast scroller shows the initial letter. */
    byName: Boolean,
    /** A row above the artists (e.g. chips), spanning the full width. */
    header: (@Composable () -> Unit)? = null,
    /** [header] stays pinned above while scrolling, see [PinnableHeaderBox]. */
    pinHeader: Boolean = false,
    /** Sort and filter: if they change, the grid shows its start ([ShowStartOnNewFront]). */
    resetKey: Any? = null,
) {
    val state = rememberLazyGridState()
    ScrollToTopEffect(state)
    ShowStartOnNewFront(artists, state, { it.id }, resetKey = resetKey)
    PinnableHeaderBox(header, pinHeader, Modifier.fillMaxSize()) { inlineHeader ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            state = state,
            contentPadding = gridContentPadding(pinnedHeader = header != null && inlineHeader == null),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (inlineHeader != null) fullWidthItem("header", inlineHeader)
            items(artists, key = { it.id }) { artist ->
                var menu by rememberSaveable { mutableStateOf(false) }
                val name = artistLabel(artist.name)
                Column(
                    Modifier
                        .gridTile(MaterialTheme.colorScheme.surfaceContainer)
                        .combinedClickable(
                            onClick = { onArtistClick(artist.id) },
                            onLongClickLabel = stringResource(R.string.action_more),
                            onLongClick = { menu = true },
                        )
                        .padding(GridTilePadding),
                ) {
                    if (menu) ArtistMenu(artist.id, name, onDismiss = { menu = false })
                    ArtistAvatar(artistId = artist.id, modifier = Modifier.fillMaxWidth(), iconSize = 64.dp)
                    Text(
                        name,
                        style = MaterialTheme.typography.titleSmall,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        pluralStringResource(R.plurals.album_count, artist.albumCount, artist.albumCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        val offset = if (inlineHeader != null) 1 else 0
        LazyGridFastScroller(state, labelAt = if (byName) { index ->
            foldedLetterOf(artists.getOrNull((index - offset).coerceAtLeast(0))?.name.orEmpty().sortKey())
        } else null)
    }
}

/**
 * Songs with "Play" and "Shuffle" at the top like album, playlist and artist; also for favorites. [header] (chips) above the
 * buttons; if it leaves no songs, a hint instead of the buttons.
 */
@Composable
fun SongList(
    songs: List<Song>,
    onSongClick: (Int) -> Unit,
    onShuffle: () -> Unit,
    actions: SongActions,
    /** Fast scroller label for each song (e.g. the initial letter); `null`: thumb only. */
    scrollLabel: ((Song) -> String)? = null,
    header: (@Composable () -> Unit)? = null,
    /** Sort and filter: if they change, the list shows its start ([ShowStartOnNewFront]). */
    resetKey: Any? = null,
) {
    val state = rememberLazyListState()
    ScrollToTopEffect(state)
    // A song found by a sync ("Recently added") appears at the top in view.
    ShowStartOnNewFront(songs, state, { it.id }, resetKey = resetKey)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (header != null) {
                item(key = "header") { Box(Modifier.padding(start = GroupMargin + 4.dp, end = GroupMargin, top = 8.dp)) { header() } }
            }
            item(key = "play") {
                if (songs.isEmpty()) {
                    Text(
                        stringResource(R.string.library_filter_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 16.dp),
                    )
                } else {
                    PlayShuffleRow(
                        onPlay = { onSongClick(0) },
                        onShuffle = onShuffle,
                        modifier = Modifier.padding(horizontal = GroupMargin + 12.dp, vertical = 4.dp),
                    )
                }
            }
            groupedItemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                SongListItem(song = song, onClick = { onSongClick(index) }, actions = actions)
            }
        }
        // Before the songs: the buttons and possibly the header.
        val offset = if (header != null) 2 else 1
        LazyListFastScroller(state, labelAt = scrollLabel?.let { label -> { index -> songs.getOrNull((index - offset).coerceAtLeast(0))?.let(label).orEmpty() } })
    }
}
