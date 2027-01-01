package de.kleinabersmart.earloft.ui

import androidx.navigation3.runtime.NavKey
import de.kleinabersmart.earloft.ui.components.LocalOpenSetting
import de.kleinabersmart.earloft.ui.components.LocalCurrentSongId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.material3.LocalTextStyle
import kotlin.math.roundToInt
import de.kleinabersmart.earloft.ui.components.LocalLibraryLinks
import de.kleinabersmart.earloft.ui.components.LibraryLinks
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.nestedScroll
import de.kleinabersmart.earloft.ui.player.LocalMiniPlayerScrollHide
import de.kleinabersmart.earloft.ui.player.MINI_PLAYER_SCROLL_BACK
import de.kleinabersmart.earloft.ui.player.MiniPlayerScrollHide
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.window.core.layout.WindowSizeClass
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.kleinabersmart.earloft.ui.theme.PlayerColorTheme
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.data.backup.MissingCredentials
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.navigation.AboutRoute
import de.kleinabersmart.earloft.navigation.AddAudiobookshelfRoute
import de.kleinabersmart.earloft.navigation.BookRoute
import de.kleinabersmart.earloft.navigation.PodcastInfoRoute
import de.kleinabersmart.earloft.navigation.BookQueueRoute
import de.kleinabersmart.earloft.navigation.PodcastQueueRoute
import de.kleinabersmart.earloft.navigation.PodcastQueueSearchRoute
import de.kleinabersmart.earloft.navigation.PodcastHistoryRoute
import de.kleinabersmart.earloft.navigation.PodcastYearReviewRoute
import de.kleinabersmart.earloft.navigation.BookYearReviewRoute
import de.kleinabersmart.earloft.ui.spoken.BookYearReviewScreen
import de.kleinabersmart.earloft.ui.spoken.SpokenModeViewModel
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.navigation.EpisodeTranscriptRoute
import de.kleinabersmart.earloft.ui.spoken.EpisodeTranscriptScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastYearReviewScreen
import de.kleinabersmart.earloft.navigation.BookmarksRoute
import de.kleinabersmart.earloft.ui.spoken.BookmarksScreen
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.ui.spoken.PodcastHistoryScreen
import de.kleinabersmart.earloft.navigation.PodcastRoute
import de.kleinabersmart.earloft.navigation.PodcastSearchRoute
import de.kleinabersmart.earloft.navigation.PodcastSettingsRoute
import de.kleinabersmart.earloft.navigation.AddPodcastRoute
import de.kleinabersmart.earloft.navigation.ArchivedPodcastsRoute
import de.kleinabersmart.earloft.navigation.ArdBookRoute
import de.kleinabersmart.earloft.navigation.ArdShowRoute
import de.kleinabersmart.earloft.navigation.ArdSoundsRoute
import de.kleinabersmart.earloft.navigation.PodcastPreviewRoute
import de.kleinabersmart.earloft.ui.spoken.AddPodcastScreen
import de.kleinabersmart.earloft.ui.spoken.ArdBookPreviewScreen
import de.kleinabersmart.earloft.ui.spoken.ArdShowScreen
import de.kleinabersmart.earloft.ui.spoken.ArdSoundsScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastPreviewScreen
import de.kleinabersmart.earloft.navigation.AddServerRoute
import de.kleinabersmart.earloft.navigation.CoverKey
import de.kleinabersmart.earloft.navigation.CoverKind
import de.kleinabersmart.earloft.navigation.CoverTaps
import de.kleinabersmart.earloft.navigation.LocalPageCover
import de.kleinabersmart.earloft.navigation.pageCover
import de.kleinabersmart.earloft.navigation.AlbumRoute
import de.kleinabersmart.earloft.navigation.LocalCoverTaps
import de.kleinabersmart.earloft.navigation.ArtistRoute
import de.kleinabersmart.earloft.navigation.MusicYearReviewRoute
import de.kleinabersmart.earloft.navigation.AppearanceSettingsRoute
import de.kleinabersmart.earloft.navigation.SettingsAreaRoute
import de.kleinabersmart.earloft.navigation.SettingsSearchRoute
import de.kleinabersmart.earloft.navigation.SettingsTopicRoute
import de.kleinabersmart.earloft.navigation.SleepTimerSettingsRoute
import de.kleinabersmart.earloft.navigation.SyncBackupSettingsRoute
import de.kleinabersmart.earloft.ui.settings.AppearanceSettingsScreen
import de.kleinabersmart.earloft.ui.settings.AreaSettingsScreen
import de.kleinabersmart.earloft.ui.settings.SettingsSearchScreen
import de.kleinabersmart.earloft.ui.settings.ArchivedPodcastsScreen
import de.kleinabersmart.earloft.ui.settings.SettingsTopic
import de.kleinabersmart.earloft.ui.settings.SettingsTopicActions
import de.kleinabersmart.earloft.ui.settings.SleepTimerSettingsScreen
import de.kleinabersmart.earloft.ui.settings.SyncBackupSettingsScreen
import de.kleinabersmart.earloft.ui.settings.TopicSettingsScreen
import de.kleinabersmart.earloft.ui.settings.areaRowKey
import de.kleinabersmart.earloft.core.ui.settings.LocalSettingsHighlight
import de.kleinabersmart.earloft.core.ui.settings.SettingsHighlight
import de.kleinabersmart.earloft.navigation.DownloadsRoute
import de.kleinabersmart.earloft.navigation.EditAudiobookshelfRoute
import de.kleinabersmart.earloft.navigation.WebDavBooksRoute
import de.kleinabersmart.earloft.navigation.EditServerRoute
import de.kleinabersmart.earloft.navigation.FavoritesRoute
import de.kleinabersmart.earloft.navigation.HomeRoute
import de.kleinabersmart.earloft.navigation.LibraryRoute
import de.kleinabersmart.earloft.navigation.LicensesRoute
import de.kleinabersmart.earloft.navigation.PrivacyRoute
import de.kleinabersmart.earloft.navigation.LocalSharedTransitionScope
import de.kleinabersmart.earloft.navigation.ListDetailSceneStrategy
import de.kleinabersmart.earloft.navigation.ListDetailSceneStrategy.Companion.detailPane
import de.kleinabersmart.earloft.navigation.ListDetailSceneStrategy.Companion.listPane
import de.kleinabersmart.earloft.navigation.ListDetailSceneStrategy.Companion.nestedDetailPane
import de.kleinabersmart.earloft.navigation.Navigator
import de.kleinabersmart.earloft.navigation.BookGroupKind
import de.kleinabersmart.earloft.navigation.BookGroupRoute
import de.kleinabersmart.earloft.navigation.NowPlayingRoute
import de.kleinabersmart.earloft.navigation.PlaylistRoute
import de.kleinabersmart.earloft.navigation.SmartPlaylistEditorRoute
import de.kleinabersmart.earloft.navigation.SmartPlaylistRoute
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistEditorScreen
import de.kleinabersmart.earloft.ui.playlists.SmartPlaylistScreen
import de.kleinabersmart.earloft.navigation.QueueRoute
import de.kleinabersmart.earloft.navigation.SearchRoute
import de.kleinabersmart.earloft.navigation.SettingsRoute
import de.kleinabersmart.earloft.navigation.SetupRoute
import de.kleinabersmart.earloft.navigation.WatchSettingsRoute
import de.kleinabersmart.earloft.navigation.CustomizeLayoutRoute
import de.kleinabersmart.earloft.navigation.DeviceSyncRoute
import de.kleinabersmart.earloft.navigation.PairCarRoute
import de.kleinabersmart.earloft.navigation.NotificationSettingsRoute
import de.kleinabersmart.earloft.ui.settings.NotificationSettingsScreen
import de.kleinabersmart.earloft.ui.settings.PairCarScreen
import de.kleinabersmart.earloft.navigation.GpodderConnectRoute
import de.kleinabersmart.earloft.core.ui.devicesync.DeviceSyncScreen
import de.kleinabersmart.earloft.core.ui.devicesync.GpodderConnectScreen
import de.kleinabersmart.earloft.navigation.TOP_LEVEL_ROUTES
import de.kleinabersmart.earloft.navigation.TopLevelDestination
import de.kleinabersmart.earloft.navigation.isFullScreenPlayer
import de.kleinabersmart.earloft.navigation.rememberNavigationState
import de.kleinabersmart.earloft.ui.components.LocalOfflineController
import de.kleinabersmart.earloft.ui.components.LocalMixController
import de.kleinabersmart.earloft.ui.components.LocalShareController
import de.kleinabersmart.earloft.ui.components.LocalWatchController
import de.kleinabersmart.earloft.ui.components.rememberOfflineController
import de.kleinabersmart.earloft.ui.components.rememberMixController
import de.kleinabersmart.earloft.ui.components.rememberShareController
import de.kleinabersmart.earloft.ui.components.rememberWatchController
import de.kleinabersmart.earloft.ui.downloads.DownloadsScreen
import de.kleinabersmart.earloft.ui.home.HomeScreen
import de.kleinabersmart.earloft.ui.library.AlbumScreen
import de.kleinabersmart.earloft.ui.library.ArtistScreen
import de.kleinabersmart.earloft.ui.library.GenreRequests
import de.kleinabersmart.earloft.ui.library.MusicYearReviewScreen
import de.kleinabersmart.earloft.ui.library.FavoritesScreen
import de.kleinabersmart.earloft.ui.layout.CustomizeLayoutScreen
import de.kleinabersmart.earloft.ui.layout.LayoutPage
import de.kleinabersmart.earloft.ui.library.LibraryScreen
import de.kleinabersmart.earloft.BuildConfig
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.ui.player.MiniPlayer
import de.kleinabersmart.earloft.ui.player.NowPlayingScreen
import de.kleinabersmart.earloft.ui.player.PlayerViewModel
import de.kleinabersmart.earloft.ui.player.QueueScreen
import de.kleinabersmart.earloft.ui.player.swipeToDismiss
import de.kleinabersmart.earloft.ui.playlists.PlaylistScreen
import de.kleinabersmart.earloft.ui.search.SearchScreen
import de.kleinabersmart.earloft.ui.settings.AboutScreen
import de.kleinabersmart.earloft.ui.settings.LicensesScreen
import de.kleinabersmart.earloft.ui.settings.PrivacyScreen
import de.kleinabersmart.earloft.ui.settings.SettingsScreen
import de.kleinabersmart.earloft.ui.settings.WatchSettingsScreen
import de.kleinabersmart.earloft.ui.setup.SetupExitDialog
import de.kleinabersmart.earloft.ui.setup.SetupScreen
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbarHeight
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarViewModel
import de.kleinabersmart.earloft.ui.spoken.BookLaunchEffect
import de.kleinabersmart.earloft.ui.spoken.BookPlayerScreen
import de.kleinabersmart.earloft.ui.spoken.BookPlayerViewModel
import de.kleinabersmart.earloft.ui.spoken.BookScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastHomeScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastInfoScreen
import de.kleinabersmart.earloft.ui.spoken.BookQueueScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastQueueScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastQueueSearchScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastSearchScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastSettingsScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastLibraryScreen
import de.kleinabersmart.earloft.ui.spoken.PodcastScreen
import de.kleinabersmart.earloft.ui.spoken.SpokenHomeScreen
import de.kleinabersmart.earloft.ui.spoken.SpokenLibraryScreen
import de.kleinabersmart.earloft.ui.spoken.SpokenMiniPlayer
import de.kleinabersmart.earloft.ui.spoken.BookGroupScreen
import de.kleinabersmart.earloft.ui.spoken.SpokenModeHost
import de.kleinabersmart.earloft.ui.spoken.LocalBookDownloads
import de.kleinabersmart.earloft.ui.spoken.LocalFeedDownloads
import de.kleinabersmart.earloft.ui.spoken.bookFraction
import de.kleinabersmart.earloft.ui.spoken.rememberBookDownloads
import de.kleinabersmart.earloft.ui.spoken.rememberFeedDownloads
import de.kleinabersmart.earloft.ui.components.LocalScrollToTop
import de.kleinabersmart.earloft.ui.components.ScrollToTopRequests
import de.kleinabersmart.earloft.ui.components.LocalCollectionFavorites
import de.kleinabersmart.earloft.ui.components.rememberCollectionFavorites
import de.kleinabersmart.earloft.core.ui.spoken.AudiobookshelfFormScreen
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkPermissionPrompt
import de.kleinabersmart.earloft.core.ui.components.LocalTabResetGuard
import de.kleinabersmart.earloft.core.ui.settings.ServerFormScreen
import de.kleinabersmart.earloft.core.ui.components.TabResetGuard
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookFormScreen
import de.kleinabersmart.earloft.navigation.YearRecapRoute
import de.kleinabersmart.earloft.ui.recap.YearRecapScreen
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun EarLoftApp(
    openNowPlaying: Boolean = false,
    onNowPlayingOpened: () -> Unit = {},
    requestHomeNetwork: Boolean = false,
    onHomeNetworkRequested: () -> Unit = {},
    openDeviceSync: Boolean = false,
    onDeviceSyncOpened: () -> Unit = {},
    sharedFeedUrl: String? = null,
    onSharedFeedOpened: () -> Unit = {},
    pairingLink: String? = null,
    onPairingLinkOpened: () -> Unit = {},
    newContentTarget: NewContentTarget? = null,
    onNewContentOpened: () -> Unit = {},
    alwaysShowNavigationBar: Boolean = true,
    hideMiniPlayerOnScroll: Boolean = true,
    showSetup: Boolean = false,
    /** Ends the setup for good; returns the area it switched to, if any. */
    onSetupFinished: suspend () -> SpokenMode? = { null },
    playerViewModel: PlayerViewModel = hiltViewModel(),
) {
    val navigationState = rememberNavigationState(
        startRoute = HomeRoute,
        topLevelRoutes = TOP_LEVEL_ROUTES,
    )
    // The wizard is already on top in the first frame; from an effect it would only come afterwards and the home page would flash briefly.
    val navigator = remember(navigationState) { Navigator(navigationState).apply { if (showSetup) showSetup() } }
    LaunchedEffect(openNowPlaying) {
        if (openNowPlaying) {
            navigator.showNowPlaying()
            onNowPlayingOpened()
        }
    }
    // Tap on the sync notification (sign in again): Settings → Sync and backup → Sync between devices.
    LaunchedEffect(openDeviceSync) {
        if (openDeviceSync) {
            navigator.navigate(SettingsRoute)
            navigator.navigate(SyncBackupSettingsRoute)
            navigator.navigate(DeviceSyncRoute)
            onDeviceSyncOpened()
        }
    }
    LaunchedEffect(pairingLink) {
        if (pairingLink != null && BuildConfig.CAR_PAIRING) {
            navigator.navigate(PairCarRoute(pairingLink))
            onPairingLinkOpened()
        }
    }
    // A shared podcast address opens the preview like a directory hit; until the feed is loaded, the
    // address serves as the title.
    LaunchedEffect(sharedFeedUrl) {
        if (sharedFeedUrl != null) {
            navigator.navigate(PodcastPreviewRoute(sharedFeedUrl, title = sharedFeedUrl, author = "", imageUrl = null))
            onSharedFeedOpened()
        }
    }
    // Tap on a new-content notification or a widget of one item (the area is already selected): Home, for exactly one album,
    // podcast, book, artist or author its page on top; the queue widget's heading the podcast queue.
    LaunchedEffect(newContentTarget) {
        val target = newContentTarget ?: return@LaunchedEffect
        navigator.navigate(HomeRoute)
        when {
            target.albumId != null -> navigator.navigate(AlbumRoute(target.albumId))
            target.feedId != null -> navigator.navigate(PodcastRoute(target.feedId))
            target.bookId != null -> navigator.navigate(BookRoute(target.bookId))
            target.artistId != null -> navigator.navigate(ArtistRoute(target.artistId))
            target.authorName != null -> navigator.navigate(BookGroupRoute(BookGroupKind.AUTHOR, target.authorName))
            target.podcastQueue -> navigator.navigate(PodcastQueueRoute)
            target.ardShowId != null -> {
                navigator.navigate(ArdSoundsRoute())
                navigator.navigate(ArdShowRoute(target.ardShowId, target.ardShowTitle.orEmpty()))
            }
        }
        onNewContentOpened()
    }
    // Setup wizard (concept 15): on first start on top of Home. "Back" on its first page asks whether to end it.
    var confirmSetupExit by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showSetup) {
        if (showSetup) navigator.showSetup()
    }
    val areaSwitch: SpokenModeViewModel = hiltViewModel()
    val setupScope = rememberCoroutineScope()
    val finishSetup: () -> Unit = {
        confirmSetupExit = false
        setupScope.launch {
            // The page beneath must start in the new area: its pager would save the previous one again.
            val area = onSetupFinished()
            if (area != null) withTimeoutOrNull(START_AREA_TIMEOUT_MS) { areaSwitch.loaded.first { it?.mode == area } }
            navigator.closeSetup()
        }
    }

    // Only derive here: otherwise every player change (play/pause, title, queue, speed) would recompose navigation and
    // scaffold. Only the mini player reads the full state.
    val playerState = playerViewModel.state.collectAsStateWithLifecycle()
    // Only while started: a permanent observer would keep the playback service bound in the background (review T9).
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(playerViewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { playerViewModel.keepMiniPlayerInSync() }
    }
    val playsSpoken by remember { derivedStateOf { playerState.value.spoken != null } }

    // From medium width on (tablet, foldable, phone in landscape) navigation rail instead of bottom bar,
    // from expanded width on additionally list and detail side by side.
    val windowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val navigationSuiteType = if (windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)) {
        NavigationSuiteType.NavigationRail
    } else {
        NavigationSuiteType.NavigationBar
    }
    val twoPane = windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)
    val sceneStrategy = remember(twoPane) { ListDetailSceneStrategy(twoPane) }

    // Side by side the tile stays visible next to the album, so the cover only flies between full pages.
    val coverTaps = remember { CoverTaps() }
    // Read when going back: a page opened from a tile may be left after the window became wide enough for two panes.
    val coversFly by rememberUpdatedState(!twoPane)
    val coverBack: (CoverKey?) -> Map<String, Any> = { coverFliesBackMetadata(it) { coversFly } }
    val openAlbum: (Long) -> Unit = { navigator.navigate(AlbumRoute(it, coverOrigin = coverTaps.takeOrigin(CoverKind.ALBUM, "$it"))) }
    val openArtist: (Long) -> Unit = { navigator.navigate(ArtistRoute(it)) }
    // A genre has no page of its own: the library's "Genres" tab shows it with only this genre chosen (E5).
    // Search everywhere finds music genres in the other areas too: the music area is selected first, otherwise the library
    // of the current area would open and the request would wait for the next visit to music.
    val genreRequests = remember { GenreRequests() }
    val openGenre: (String) -> Unit = {
        areaSwitch.setMode(SpokenMode.MUSIC)
        genreRequests.request(it)
        navigator.navigate(LibraryRoute)
    }
    val openBook: (Long) -> Unit = { navigator.navigate(BookRoute(it, coverOrigin = coverTaps.takeOrigin(CoverKind.BOOK, "$it"))) }
    val openPodcast: (String) -> Unit = { navigator.navigate(PodcastRoute(it, coverOrigin = coverTaps.takeOrigin(CoverKind.PODCAST, it))) }
    val openPodcastSettings: (String) -> Unit = { navigator.navigate(PodcastSettingsRoute(it)) }
    val openAddPodcast: () -> Unit = { navigator.navigate(AddPodcastRoute()) }
    val setupAudiobookshelf: () -> Unit = { navigator.navigate(AddAudiobookshelfRoute) }
    val openBookSources: () -> Unit = { navigator.navigate(SettingsTopicRoute(SpokenMode.BOOKS, SettingsTopic.SOURCES)) }
    val openArdSounds: () -> Unit = { navigator.navigate(ArdSoundsRoute()) }
    val editAudiobookshelf: (String) -> Unit = { navigator.navigate(EditAudiobookshelfRoute(it)) }
    // Mode changed: Home and Library close the pages of the previous mode (detail pane included).
    val closeDetail: () -> Unit = navigator::closeAreaPages
    val openSearch: () -> Unit = { navigator.navigate(SearchRoute()) }
    val addMusicServer: () -> Unit = { navigator.navigate(AddServerRoute) }
    // Opens a settings page at one of its rows (settings search, hints that name a setting).
    val settingsHighlight = remember { SettingsHighlight() }
    val openSetting: (NavKey, String?) -> Unit = remember(navigator) {
        { page, row ->
            navigator.closeFullScreenPlayer()
            navigator.navigate(SettingsRoute)
            settingsHighlight.request(row)
            navigator.navigate(page)
        }
    }
    // From an empty area directly to its switch (Settings → Appearance and sections).
    val openAreaSettings: (SpokenMode) -> Unit = { area -> openSetting(AppearanceSettingsRoute, areaRowKey(area)) }

    val customize: (SpokenMode, LayoutPage) -> Unit = { area, page -> navigator.navigate(CustomizeLayoutRoute(area, page)) }
    val openRecap: (SpokenMode, Int) -> Unit = { area, year -> navigator.navigate(YearRecapRoute(area, year)) }

    // Reselecting a tab on its start page scrolls the lists there back to the top.
    val scrollToTop = remember { TOP_LEVEL_ROUTES.associateWith { ScrollToTopRequests() } }

    val entryProvider = entryProvider {
        entry<HomeRoute> {
            CompositionLocalProvider(LocalScrollToTop provides scrollToTop.getValue(HomeRoute).events) {
                SpokenModeHost(
                    music = {
                        HomeScreen(
                            onAlbumClick = openAlbum,
                            onArtistClick = openArtist,
                            onOpenQueue = { navigator.navigate(QueueRoute(overPlayer = false)) },
                            onAddServer = addMusicServer,
                            onOpenRecap = openRecap,
                        )
                    },
                    podcasts = { PodcastHomeScreen(
                            onEpisodeClick = openBook,
                            onFeedClick = openPodcast,
                            onFeedSettings = openPodcastSettings,
                            onOpenQueue = { navigator.navigate(PodcastQueueRoute) },
                            onAddPodcast = openAddPodcast,
                            onOpenRecap = openRecap,
                        ) },
                    books = {
                        SpokenHomeScreen(
                            onBookClick = openBook,
                            onOpenQueue = { navigator.navigate(BookQueueRoute) },
                            onOtherSource = openBookSources,
                            onEditServer = editAudiobookshelf,
                            onOpenArdSounds = openArdSounds,
                            onOpenRecap = openRecap,
                        )
                    },
                    onModeChange = closeDetail,
                    onSearch = openSearch,
                    onOpenAreaSettings = openAreaSettings,
                    onCustomize = { customize(it, LayoutPage.HOME) },
                )
            }
        }
        entry<LibraryRoute>(metadata = listPane()) {
            CompositionLocalProvider(LocalScrollToTop provides scrollToTop.getValue(LibraryRoute).events) {
                SpokenModeHost(
                    music = {
                        LibraryScreen(
                            onAlbumClick = openAlbum,
                            onArtistClick = openArtist,
                            onGenreClick = openGenre,
                            genreRequests = genreRequests,
                            onYearReviewClick = { navigator.navigate(MusicYearReviewRoute(it)) },
                            onFavoritesClick = { navigator.navigate(FavoritesRoute) },
                            onPlaylistClick = { navigator.navigate(PlaylistRoute(it)) },
                            onSmartPlaylistClick = { navigator.navigate(SmartPlaylistRoute(it)) },
                            onEditSmartPlaylist = { navigator.navigate(SmartPlaylistEditorRoute(it)) },
                            onAddServer = addMusicServer,
                        )
                    },
                    podcasts = {
                        PodcastLibraryScreen(
                            onFeedClick = openPodcast,
                            onFeedSettings = openPodcastSettings,
                            onEpisodeClick = openBook,
                            onAddPodcast = openAddPodcast,
                            onOpenHistory = { navigator.navigate(PodcastHistoryRoute) },
                            onYearReviewClick = { navigator.navigate(PodcastYearReviewRoute(it)) },
                            onOpenBookmarks = { navigator.navigate(BookmarksRoute(BookKind.EPISODE)) },
                        )
                    },
                    books = {
                        SpokenLibraryScreen(
                            onBookClick = openBook,
                            onGroupClick = { kind, name -> navigator.navigate(BookGroupRoute(kind, name)) },
                            onOpenBookmarks = { navigator.navigate(BookmarksRoute(BookKind.BOOK)) },
                            onYearReviewClick = { navigator.navigate(BookYearReviewRoute(it)) },
                            onOtherSource = openBookSources,
                            onEditServer = editAudiobookshelf,
                        )
                    },
                    onModeChange = closeDetail,
                    onSearch = openSearch,
                    onOpenAreaSettings = openAreaSettings,
                    onCustomize = { customize(it, LayoutPage.LIBRARY) },
                )
            }
        }
        entry<BookRoute>(metadata = { route -> coverBack(route.pageCover) }) { route ->
            CompositionLocalProvider(LocalPageCover provides route.pageCover) {
                BookScreen(
                    bookId = route.bookId,
                    onBack = { navigator.goBack(route) },
                    onOpenFeed = navigator::showFeed,
                    onOpenGroup = { kind, name -> navigator.navigate(BookGroupRoute(kind, name)) },
                    // After uploading, the book on the server takes the place of this page.
                    onReplaceBook = { navigator.replaceTop(BookRoute(it)) },
                    onOpenTranscript = { navigator.navigate(EpisodeTranscriptRoute(route.bookId)) },
                )
            }
        }
        entry<EpisodeTranscriptRoute> { route ->
            EpisodeTranscriptScreen(bookId = route.bookId, onBack = { navigator.goBack(route) })
        }
        entry<ArdSoundsRoute>(metadata = detailPane()) { route ->
            ArdSoundsScreen(
                onBack = { navigator.goBack(route) },
                onShow = { navigator.navigate(ArdShowRoute(it.id, it.title)) },
                onBook = { navigator.navigate(ArdBookRoute(it.key, it.title)) },
                onOpenBook = openBook,
            )
        }
        entry<ArdShowRoute>(metadata = nestedDetailPane()) { route ->
            ArdShowScreen(
                showId = route.showId,
                title = route.title,
                onBack = { navigator.goBack(route) },
                onBook = { navigator.navigate(ArdBookRoute(it.key, it.title)) },
                onOpenBook = openBook,
            )
        }
        entry<ArdBookRoute>(metadata = nestedDetailPane()) { route ->
            // In the library the book page takes the place of the preview.
            ArdBookPreviewScreen(
                key = route.key,
                title = route.title,
                onBack = { navigator.goBack(route) },
                onAdded = { navigator.replaceTop(BookRoute(it)) },
            )
        }
        entry<PodcastRoute>(metadata = { route -> detailPane() + coverBack(route.pageCover) }) { route ->
            CompositionLocalProvider(LocalPageCover provides route.pageCover) {
                PodcastScreen(
                    feedId = route.feedId,
                    onBack = { navigator.goBack(route) },
                    onEpisodeClick = openBook,
                    onInfo = { navigator.navigate(PodcastInfoRoute(route.feedId)) },
                    onSettings = { navigator.navigate(PodcastSettingsRoute(route.feedId)) },
                    onSearch = { navigator.navigate(PodcastSearchRoute(route.feedId)) },
                    // Subscribed to a trial from the wizard: back to the wizard.
                    onSubscribed = { if (navigator.inSetup) navigator.returnToSetup() },
                )
            }
        }
        entry<AddPodcastRoute>(metadata = detailPane()) { route ->
            AddPodcastScreen(
                onBack = { navigator.goBack(route) },
                onFeedAdded = navigator::showAddedFeed,
                onOpenFeed = openPodcast,
                onPreview = { navigator.navigate(PodcastPreviewRoute(it.feedUrl, it.title, it.author, it.imageUrl)) },
                onOpenSettings = { navigator.navigate(SettingsTopicRoute(SpokenMode.PODCASTS, SettingsTopic.SOURCES)) },
            )
        }
        entry<PodcastPreviewRoute>(metadata = nestedDetailPane()) { route ->
            // The preview only loads and then makes room for the page of the (trial) subscription; Back leads to the hits.
            PodcastPreviewScreen(
                feedUrl = route.feedUrl,
                title = route.title,
                author = route.author,
                imageUrl = route.imageUrl,
                onBack = { navigator.goBack(route) },
                onOpened = { navigator.replaceTop(PodcastRoute(it)) },
            )
        }
        entry<PodcastInfoRoute>(metadata = nestedDetailPane()) { route ->
            PodcastInfoScreen(
                feedId = route.feedId,
                onBack = { navigator.goBack(route) },
                // A recommendation opens like a directory hit: as a preview, or the subscription if it already exists. The podcast
                // itself is the page beneath: back to it instead of a second copy on top.
                onRecommendation = { navigator.navigate(PodcastPreviewRoute(it.feedUrl, it.title, it.author, it.imageUrl)) },
                onOpenFeed = navigator::showFeed,
            )
        }
        entry<PodcastSettingsRoute>(metadata = nestedDetailPane()) { route ->
            PodcastSettingsScreen(
                feedId = route.feedId,
                onBack = { navigator.goBack(route) },
                // The subscription is gone: close all its pages (the settings can also be opened directly from the long-press menu).
                onUnsubscribed = { navigator.closeFeed(route.feedId) },
            )
        }
        entry<BookGroupRoute>(metadata = detailPane()) { route ->
            BookGroupScreen(
                kind = route.kind,
                name = route.name,
                onBack = { navigator.goBack(route) },
                onBookClick = openBook,
                onGroupClick = { kind, name -> navigator.navigate(BookGroupRoute(kind, name)) },
            )
        }
        entry<AddAudiobookshelfRoute>(metadata = detailPane()) { route -> AudiobookshelfFormScreen(serverId = null, onDone = { navigator.goBack(route) }) }
        entry<WebDavBooksRoute>(metadata = detailPane()) { route -> WebDavBookFormScreen(serverId = route.serverId, onDone = { navigator.goBack(route) }) }
        entry<EditAudiobookshelfRoute>(metadata = detailPane()) { route ->
            AudiobookshelfFormScreen(serverId = route.serverId, onDone = { navigator.goBack(route) })
        }
        entry<FavoritesRoute>(metadata = detailPane()) { route ->
            FavoritesScreen(onBack = { navigator.goBack(route) }, onAlbumClick = openAlbum, onArtistClick = openArtist)
        }
        entry<BookmarksRoute>(metadata = detailPane()) { route ->
            BookmarksScreen(kind = route.kind, onBack = { navigator.goBack(route) }, onBookClick = openBook)
        }
        entry<PodcastHistoryRoute>(metadata = detailPane()) { route ->
            PodcastHistoryScreen(onBack = { navigator.goBack(route) }, onEpisodeClick = openBook, onFeedClick = openPodcast)
        }
        entry<YearRecapRoute> { route ->
            YearRecapScreen(
                area = route.area,
                year = route.year,
                onClose = { navigator.goBack(route) },
                // In place of the story: back leads to where it was opened.
                onDetails = {
                    navigator.goBack(route)
                    navigator.navigate(
                        when (route.area) {
                            SpokenMode.MUSIC -> MusicYearReviewRoute(route.year)
                            SpokenMode.PODCASTS -> PodcastYearReviewRoute(route.year)
                            SpokenMode.BOOKS -> BookYearReviewRoute(route.year)
                        },
                    )
                },
            )
        }
        entry<PodcastYearReviewRoute>(metadata = detailPane()) { route ->
            PodcastYearReviewScreen(
                year = route.year,
                onBack = { navigator.goBack(route) },
                onOpenStory = { openRecap(SpokenMode.PODCASTS, route.year) },
                onFeedClick = openPodcast,
                onEpisodeClick = openBook,
            )
        }
        entry<BookYearReviewRoute>(metadata = detailPane()) { route ->
            BookYearReviewScreen(
                year = route.year,
                onBack = { navigator.goBack(route) },
                onOpenStory = { openRecap(SpokenMode.BOOKS, route.year) },
                onBookClick = openBook,
                onGroupClick = { kind, name -> navigator.navigate(BookGroupRoute(kind, name)) },
            )
        }
        entry<PlaylistRoute>(metadata = detailPane()) { route ->
            PlaylistScreen(playlistId = route.playlistId, onBack = { navigator.goBack(route) })
        }
        entry<SmartPlaylistRoute>(metadata = detailPane()) { route ->
            SmartPlaylistScreen(
                smartPlaylistId = route.smartPlaylistId,
                onBack = { navigator.goBack(route) },
                onEdit = { navigator.navigate(SmartPlaylistEditorRoute(route.smartPlaylistId)) },
            )
        }
        // Next to the library like the playlist pages; opened from a playlist's page it takes that pane's place until saved.
        entry<SmartPlaylistEditorRoute>(metadata = detailPane()) { route ->
            SmartPlaylistEditorScreen(
                smartPlaylistId = route.smartPlaylistId,
                onBack = { navigator.goBack(route) },
                onSaved = { id ->
                    // A new one: its page takes the editor's place. An edited one: back to its page.
                    if (route.smartPlaylistId == null && id != null) navigator.replace(route, SmartPlaylistRoute(id)) else navigator.goBack(route)
                },
            )
        }
        entry<SearchRoute> { route ->
            // The area of Home or Library determines where to search.
            SearchScreen(
                onBack = { navigator.goBack(route) },
                onAlbumClick = openAlbum,
                onArtistClick = openArtist,
                onGenreClick = openGenre,
                onBookClick = openBook,
                onFeedClick = openPodcast,
                onFeedSettings = openPodcastSettings,
                onAuthorClick = { navigator.navigate(BookGroupRoute(BookGroupKind.AUTHOR, it)) },
                onNarratorClick = { navigator.navigate(BookGroupRoute(BookGroupKind.NARRATOR, it)) },
                onSeriesClick = { navigator.navigate(BookGroupRoute(BookGroupKind.SERIES, it)) },
            )
        }
        entry<PodcastSearchRoute>(metadata = nestedDetailPane()) { route ->
            PodcastSearchScreen(feedId = route.feedId, onBack = { navigator.goBack(route) }, onEpisodeClick = openBook)
        }
        entry<DownloadsRoute>(metadata = detailPane()) { route -> DownloadsScreen(
                onBack = { navigator.goBack(route) },
                onAlbumClick = openAlbum,
                onBookClick = openBook,
                onPodcastClick = openPodcast,
            ) }
        entry<AlbumRoute>(metadata = { route -> nestedDetailPane() + coverBack(route.pageCover) }) { route ->
            CompositionLocalProvider(LocalPageCover provides route.pageCover) {
                AlbumScreen(albumId = route.albumId, onBack = { navigator.goBack(route) }, onArtistClick = openArtist)
            }
        }
        entry<MusicYearReviewRoute>(metadata = detailPane()) { route ->
            MusicYearReviewScreen(
                year = route.year,
                onBack = { navigator.goBack(route) },
                onOpenStory = { openRecap(SpokenMode.MUSIC, route.year) },
                onAlbumClick = openAlbum,
                onArtistClick = openArtist,
                onGenreClick = openGenre,
            )
        }
        entry<ArtistRoute>(metadata = detailPane()) { route ->
            ArtistScreen(artistId = route.artistId, onBack = { navigator.goBack(route) }, onAlbumClick = openAlbum)
        }
        entry<NowPlayingRoute> { route ->
            // The playing item decides, not the mode: an audiobook has its own screen.
            if (playsSpoken) {
                BookPlayerScreen(onClose = { navigator.goBack(route) }, onEpisodeClick = openBook)
            } else {
                // Album and artist close the player and open on the page beneath it.
                NowPlayingScreen(
                    onClose = { navigator.goBack(route) },
                    onOpenQueue = { navigator.navigate(QueueRoute(overPlayer = true)) },
                    onOpenAlbum = {
                        navigator.closeFullScreenPlayer()
                        openAlbum(it)
                    },
                    onOpenArtist = {
                        navigator.closeFullScreenPlayer()
                        openArtist(it)
                    },
                )
            }
        }
        entry<QueueRoute> { route -> QueueScreen(onBack = { navigator.goBack(route) }) }
        entry<PodcastQueueRoute> { route ->
            PodcastQueueScreen(
                onBack = { navigator.goBack(route) },
                onSearch = { navigator.navigate(PodcastQueueSearchRoute) },
                onEpisodeClick = openBook,
            )
        }
        entry<PodcastQueueSearchRoute> { route -> PodcastQueueSearchScreen(onBack = { navigator.goBack(route) }, onEpisodeClick = openBook) }
        entry<BookQueueRoute> { route -> BookQueueScreen(onBack = { navigator.goBack(route) }, onBookClick = openBook) }
        entry<SettingsRoute>(metadata = listPane()) {
            CompositionLocalProvider(LocalScrollToTop provides scrollToTop.getValue(SettingsRoute).events) {
                SettingsScreen(
                    onSearch = { navigator.navigate(SettingsSearchRoute) },
                    onOpenArea = { navigator.navigate(SettingsAreaRoute(it)) },
                    onOpenWatch = { navigator.navigate(WatchSettingsRoute) },
                    onOpenAppearance = { navigator.navigate(AppearanceSettingsRoute) },
                    onOpenDownloads = { navigator.navigate(DownloadsRoute) },
                    onOpenNotifications = { navigator.navigate(NotificationSettingsRoute) },
                    onOpenSyncBackup = { navigator.navigate(SyncBackupSettingsRoute) },
                    onOpenAbout = { navigator.navigate(AboutRoute) },
                )
            }
        }
        entry<SettingsSearchRoute>(metadata = detailPane()) { route ->
            SettingsSearchScreen(
                onBack = { navigator.goBack(route) },
                onOpen = {
                    settingsHighlight.request(it.key)
                    navigator.navigate(it.route)
                },
            )
        }
        entry<AppearanceSettingsRoute>(metadata = detailPane()) { route -> AppearanceSettingsScreen(onBack = { navigator.goBack(route) }) }
        entry<SyncBackupSettingsRoute>(metadata = detailPane()) { route ->
            SyncBackupSettingsScreen(onBack = { navigator.goBack(route) }, onOpenDeviceSync = { navigator.navigate(DeviceSyncRoute) })
        }
        entry<SleepTimerSettingsRoute>(metadata = detailPane()) { route -> SleepTimerSettingsScreen(onBack = { navigator.goBack(route) }) }
        entry<NotificationSettingsRoute>(metadata = detailPane()) { route ->
            NotificationSettingsScreen(onBack = { navigator.goBack(route) })
        }
        entry<DeviceSyncRoute>(metadata = detailPane()) { route ->
            // Without car pairing (release builds until the car app is out) the screen shows no "Pair car" row.
            val carPairing = BuildConfig.CAR_PAIRING
            DeviceSyncScreen(
                onBack = { navigator.goBack(route) },
                onConnect = { navigator.navigate(GpodderConnectRoute()) },
                onReconnect = { navigator.navigate(GpodderConnectRoute(reconnect = true)) },
                onPairCar = if (carPairing) { { navigator.navigate(PairCarRoute()) } } else null,
            )
        }
        // A build constant: without car pairing R8 drops the page.
        if (BuildConfig.CAR_PAIRING) {
            entry<PairCarRoute>(metadata = detailPane()) { route ->
                PairCarScreen(onBack = { navigator.goBack(route) }, link = route.link)
            }
        }
        entry<GpodderConnectRoute>(metadata = detailPane()) { route ->
            GpodderConnectScreen(onBack = { navigator.goBack(route) }, onDone = { navigator.goBack(route) }, reconnect = route.reconnect)
        }
        entry<SettingsAreaRoute>(metadata = detailPane()) { route ->
            AreaSettingsScreen(
                area = route.area,
                onBack = { navigator.goBack(route) },
                onOpenTopic = { navigator.navigate(SettingsTopicRoute(route.area, it)) },
                onOpenFeed = openPodcast,
            )
        }
        entry<SettingsTopicRoute>(metadata = detailPane()) { route ->
            TopicSettingsScreen(
                area = route.area,
                topic = route.topic,
                onBack = { navigator.goBack(route) },
                actions = SettingsTopicActions(
                    onAddMusicServer = addMusicServer,
                    onEditMusicServer = { navigator.navigate(EditServerRoute(it)) },
                    onAddBookServer = setupAudiobookshelf,
                    onEditBookServer = editAudiobookshelf,
                    onAddWebDav = { navigator.navigate(WebDavBooksRoute()) },
                    onEditWebDav = { navigator.navigate(WebDavBooksRoute(it)) },
                    onCustomize = { customize(it, LayoutPage.HOME) },
                    onOpenSleepTimer = { navigator.navigate(SleepTimerSettingsRoute) },
                    onAddPodcast = openAddPodcast,
                    onOpenArchivedPodcasts = { navigator.navigate(ArchivedPodcastsRoute) },
                ),
            )
        }
        entry<ArchivedPodcastsRoute>(metadata = detailPane()) { route -> ArchivedPodcastsScreen(onBack = { navigator.goBack(route) }) }
        entry<CustomizeLayoutRoute>(metadata = detailPane()) { route ->
            CustomizeLayoutScreen(area = route.area, page = route.page, onBack = { navigator.goBack(route) })
        }
        entry<WatchSettingsRoute>(metadata = detailPane()) { route -> WatchSettingsScreen(onBack = { navigator.goBack(route) }) }
        entry<AboutRoute>(metadata = detailPane()) { route ->
            AboutScreen(
                onBack = { navigator.goBack(route) },
                onOpenLicenses = { navigator.navigate(LicensesRoute) },
                onOpenPrivacy = { navigator.navigate(PrivacyRoute) },
                onOpenSetup = navigator::showSetup,
            )
        }
        entry<LicensesRoute>(metadata = detailPane()) { route -> LicensesScreen(onBack = { navigator.goBack(route) }) }
        entry<PrivacyRoute>(metadata = detailPane()) { route -> PrivacyScreen(onBack = { navigator.goBack(route) }) }
        entry<AddServerRoute>(metadata = detailPane()) { route ->
            ServerFormScreen(
                sourceId = null,
                onDone = { navigator.goBack(route) },
                onAlreadySetUp = { navigator.replaceTop(EditServerRoute(it, alreadySetUp = true)) },
            )
        }
        entry<EditServerRoute>(metadata = detailPane()) { route ->
            ServerFormScreen(sourceId = route.sourceId, onDone = { navigator.goBack(route) }, alreadySetUp = route.alreadySetUp)
        }
        entry<SetupRoute> { route ->
            // On the first page "Back" asks whether to end the wizard. Here rather than via `NavDisplay`: its predictive gesture would
            // already show the page beneath and snap back before the question (review4 T37).
            BackHandler(enabled = navigator.onFirstSetupPage && navigator.currentRoute == route) { confirmSetupExit = true }
            SetupScreen(
                page = route.page,
                onNext = { navigator.navigate(SetupRoute(it)) },
                onBack = { navigator.goBack(route) },
                onSkip = { confirmSetupExit = true },
                onFinish = finishSetup,
                onAddMusicServer = addMusicServer,
                onEditMusicServer = { navigator.navigate(EditServerRoute(it)) },
                onAddPodcast = openAddPodcast,
                onAddAudiobookshelf = setupAudiobookshelf,
                onEditAudiobookshelf = { navigator.navigate(EditAudiobookshelfRoute(it)) },
                onAddWebDavBooks = { navigator.navigate(WebDavBooksRoute()) },
                onEditWebDavBooks = { navigator.navigate(WebDavBooksRoute(it)) },
            )
        }
    }

    // Navigation bar (bottom or as a rail on the left) optionally stays visible in the player too; the mini player is always omitted there.
    // Neither of them in the wizard, not even in the forms opened from it; it only ends via its buttons.
    // The story of a year review has the whole screen, whatever the setting.
    val inStory = navigator.currentRoute is YearRecapRoute
    val showMiniPlayer = !navigator.currentRoute.isFullScreenPlayer && !navigator.inSetup && !inStory
    val showNavigation = !navigator.inSetup && !inStory && (alwaysShowNavigationBar || showMiniPlayer)
    val navigationSuiteState = rememberNavigationSuiteScaffoldState()
    LaunchedEffect(showNavigation) {
        if (showNavigation) navigationSuiteState.show() else navigationSuiteState.hide()
    }
    // Scrolled out of the way only for the current page: another page, area or tab brings it back.
    val scrollBackPx = with(LocalDensity.current) { MINI_PLAYER_SCROLL_BACK.toPx() }
    val miniPlayerScrollHide = remember { MiniPlayerScrollHide(showAfterPx = scrollBackPx) }
    LaunchedEffect(navigator.currentRoute, navigationState.topLevelRoute) { miniPlayerScrollHide.show() }
    // Playback starts, or the user starts something else: the mini player shows what it is. Not when the next title follows
    // on by itself or buffering ends (review H28).
    LaunchedEffect(playerViewModel) {
        playerViewModel.playbackStarts.collect { miniPlayerScrollHide.show() }
    }

    val tabResetGuard = remember(navigator) { TabResetGuard { navigator.selectTab(navigationState.topLevelRoute) } }

    HomeNetworkPermissionPrompt(
        forceRequest = requestHomeNetwork,
        onForceRequestHandled = onHomeNetworkRequested,
    )
    val snackbarModel = hiltViewModel<SnackbarViewModel>()
    val snackbars = snackbarModel.snackbars
    val snackbarHost = snackbarModel.host
    // Which message comes next, see [SnackbarQueue]; queue and host live in the view model and survive a new root.
    LaunchedEffect(snackbarModel) { snackbarModel.runQueue() }

    CompositionLocalProvider(
        LocalSnackbars provides snackbars,
        LocalOfflineController provides rememberOfflineController(),
        LocalCurrentSongId provides playerViewModel.currentSongId.collectAsStateWithLifecycle(),
        LocalWatchController provides rememberWatchController(),
        LocalShareController provides rememberShareController(),
        LocalMixController provides rememberMixController(),
        LocalCollectionFavorites provides rememberCollectionFavorites(),
        LocalBookDownloads provides rememberBookDownloads(),
        LocalFeedDownloads provides rememberFeedDownloads(),
        LocalMiniPlayerScrollHide provides miniPlayerScrollHide,
        LocalTabResetGuard provides tabResetGuard,
        LocalSettingsHighlight provides settingsHighlight,
        LocalOpenSetting provides openSetting,
        LocalLibraryLinks provides remember(navigator) {
            // From the player or the queue over it (song menus, "Go to"), the page opens beneath the player (review H30).
            LibraryLinks(
                openAlbum = {
                    navigator.closeFullScreenPlayer()
                    openAlbum(it)
                },
                openArtist = {
                    navigator.closeFullScreenPlayer()
                    openArtist(it)
                },
                artistsOfSong = playerViewModel::artistsOfSong,
            )
        },
    ) {
        SyncNoticeEffect()
        QueuedForMusicEffect()
        PlaybackFailureEffect()
        RefreshEventEffect()
        // In the wizard without "Enter": it lists the servers itself, and switching to the settings would close it.
        RestoreNoticeEffect(
            onEnter = { missing: MissingCredentials ->
                navigator.navigate(SettingsRoute)
                val area = when {
                    missing.audiobookServers == 0 -> SpokenMode.MUSIC
                    missing.musicServers == 0 -> SpokenMode.BOOKS
                    else -> null
                }
                if (area != null) {
                    navigator.navigate(SettingsAreaRoute(area))
                    navigator.navigate(SettingsTopicRoute(area, SettingsTopic.SOURCES))
                }
            }.takeUnless { navigator.inSetup },
        )
        BookLaunchEffect()
        // The screens take care of the status bar themselves and – in the full-screen player – of the navigation bar.
        NavigationSuiteScaffold(
            navigationItems = {
                TopLevelDestination.entries.forEach { destination ->
                    val selected = destination.route == navigationState.topLevelRoute
                    NavigationSuiteItem(
                        selected = selected,
                        onClick = {
                            val ownTab = destination.route == navigationState.topLevelRoute
                            if (ownTab && tabResetGuard.intercept()) {
                                // A form with unsaved input asks first; discarding resets the tab after all.
                            } else if (navigator.selectTab(destination.route)) {
                                scrollToTop.getValue(destination.route).request()
                                miniPlayerScrollHide.show()
                            }
                        },
                        // Material 3: the chosen destination filled, the others outlined.
                        icon = { Icon(painterResource(if (selected) destination.selectedIcon else destination.icon), contentDescription = null) },
                        // With large font a label that doesn't fit is hyphenated (as in the area switcher), not cut mid-word.
                        label = {
                            Text(
                                stringResource(destination.label),
                                style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Heading),
                                textAlign = TextAlign.Center,
                            )
                        },
                        navigationSuiteType = navigationSuiteType,
                    )
                }
            },
            navigationSuiteType = navigationSuiteType,
            state = navigationSuiteState,
        ) {
            // With a bottom bar the bottom inset is already consumed; with a rail this keeps lists and mini player
            // away from the gesture bar.
            val bottomInsets = if (showNavigation) WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) else WindowInsets(0)
            // Below the pages sit snackbar, mini player and bar: their height counts as already consumed for the keyboard. Otherwise
            // `imePadding()` in forms pushes up by the full keyboard height, and buttons slide out of view above empty space.
            // Read only while measuring (review H19): the mini player's animation changes it every frame, which would otherwise
            // recompose the pages and `NavDisplay` each time.
            val belowPages = remember { BelowPagesInsets() }
            val snackbarHeight = remember { mutableStateOf(0.dp) }
            val density = LocalDensity.current
            Column(Modifier.windowInsetsPadding(bottomInsets)) {
                // Shared elements (the header of Home and Library) stay in place during page transitions.
                SharedTransitionLayout(
                    Modifier
                        .weight(1f)
                        // Sees the scrolling of every page; lists below pull-to-refresh report to it themselves.
                        .nestedScroll(miniPlayerScrollHide)
                        .onGloballyPositioned { coordinates ->
                            val bottom = coordinates.positionInRoot().y + coordinates.size.height
                            val gap = coordinates.findRootCoordinates().size.height - bottom
                            belowPages.bottomPx = gap.coerceAtLeast(0f).roundToInt()
                        }
                        // As `WindowInsets`: those are united with what's already consumed. `PaddingValues` would count the
                        // navigation bar a second time (it's in `belowPages` and already consumed above, review V12).
                        .consumeWindowInsets(belowPages),
                ) {
                    CompositionLocalProvider(
                        LocalSharedTransitionScope provides this,
                        LocalSnackbarHeight provides snackbarHeight,
                        LocalCoverTaps provides coverTaps.takeUnless { twoPane },
                    ) {
                        NavDisplay(
                            entries = navigationState.toDecoratedEntries(entryProvider),
                            sceneStrategies = listOf(sceneStrategy),
                            onBack = { if (navigator.onFirstSetupPage) confirmSetupExit = true else navigator.goBack() },
                            transitionSpec = { fadeThrough() },
                            popTransitionSpec = { fadeThrough() },
                            predictivePopTransitionSpec = { predictiveBack() },
                        )
                    }
                }
                SnackbarHost(snackbarHost, Modifier.onSizeChanged { snackbarHeight.value = with(density) { it.height.toDp() } })
                // Slides down out of the way and back up; the pages above grow and shrink with it.
                AnimatedVisibility(
                    visible = showMiniPlayer && !(hideMiniPlayerOnScroll && miniPlayerScrollHide.hidden),
                    enter = expandVertically(expandFrom = Alignment.Top) + slideInVertically { it },
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + slideOutVertically { it },
                ) {
                    MiniPlayerHost(playerViewModel, playerState, onOpen = { navigator.navigate(NowPlayingRoute) })
                }
            }
        }
        if (confirmSetupExit) SetupExitDialog(onConfirm = finishSetup, onDismiss = { confirmSetupExit = false })
    }
}

/**
 * Mini player for music or audiobook. Reads [playerState] only here so changes recompose only it.
 * When paused (and not casting) it can be swiped away downwards or sideways, with "Undo"; it stays gone until the next
 * playback, even across a restart.
 */
@Composable
private fun MiniPlayerHost(playerViewModel: PlayerViewModel, playerState: State<PlayerState>, onOpen: () -> Unit) {
    val state by playerState
    val hidden by playerViewModel.miniPlayerHidden.collectAsStateWithLifecycle()
    val dismissible = !state.isPlaying && !state.isRemote
    if (hidden && dismissible) return
    val snackbars = LocalSnackbars.current
    val hiddenText = stringResource(R.string.mini_player_hidden)
    val undoText = stringResource(R.string.action_undo)
    val dismiss = Modifier.swipeToDismiss(dismissible, stringResource(R.string.mini_player_hide)) {
        playerViewModel.hideMiniPlayer()
        snackbars.show(hiddenText, actionLabel = undoText, onAction = playerViewModel::showMiniPlayer)
    }
    if (state.spoken != null) {
        val bookPlayer: BookPlayerViewModel = hiltViewModel()
        val bookSeedColor by bookPlayer.seedColor.collectAsStateWithLifecycle()
        // Without an observer the timeline would stay empty and the book progress 0.
        val bookTimeline by bookPlayer.timeline.collectAsStateWithLifecycle()
        PlayerColorTheme(bookSeedColor) {
            SpokenMiniPlayer(
                state = state,
                fractionProvider = bookPlayer::bookFraction,
                positionJumps = bookPlayer.positionJumps,
                refreshKey = bookTimeline,
                onClick = onOpen,
                onTogglePlayPause = bookPlayer::togglePlayPause,
                onSkipBack = bookPlayer::skipBack,
                onSkipForward = bookPlayer::skipForward,
                modifier = dismiss,
            )
        }
    } else if (state.hasMedia) {
        val seedColor by playerViewModel.seedColor.collectAsStateWithLifecycle()
        // Collected only here: music only, and the lyrics are only read while the mini player is there.
        val lyrics by playerViewModel.miniPlayerLyrics.collectAsStateWithLifecycle()
        PlayerColorTheme(seedColor) {
            MiniPlayer(
                state = state,
                positionProvider = { playerViewModel.currentPositionMs },
                positionJumps = playerViewModel.positionJumps,
                onClick = onOpen,
                onTogglePlayPause = playerViewModel::togglePlayPause,
                onNext = playerViewModel::next,
                modifier = dismiss,
                // Back after a pause, the last value may still belong to the previous song until it is read again.
                lyrics = lyrics?.takeIf { it.songId == state.current?.songId }?.lines,
            )
        }
    }
}

/**
 * Back gesture: the current screen follows the finger and shrinks down to 70 %, the previous one lies behind it.
 * At the end of the animation (after release) the old screen fades out and the new one is in the foreground.
 */
private fun predictiveBack() = ContentTransform(
    targetContentEnter = fadeIn(tween(300)) + scaleIn(tween(300), initialScale = 0.95f),
    initialContentExit = scaleOut(tween(300), targetScale = 0.7f) +
        slideOutHorizontally(tween(300)) { it / 4 } +
        fadeOut(tween(100, delayMillis = 200)),
    targetContentZIndex = -1f,
)

/**
 * Back from a page whose cover flies back into its tile ([CoverKey]; album, book, episode, podcast): the page shrinks a little
 * and fades out in the first half, so in the second half only the cover is on its way.
 */
private fun coverFliesBack() = ContentTransform(
    targetContentEnter = fadeIn(tween(300)) + scaleIn(tween(300), initialScale = 0.95f),
    initialContentExit = scaleOut(tween(300), targetScale = 0.9f) + fadeOut(tween(150)),
    targetContentZIndex = -1f,
)

/**
 * Back transitions of a page opened from a tile ([cover] not `null`), see [coverFliesBack]; otherwise, and when covers don't fly
 * at the moment of going back ([coversFly]: two panes), the usual ones.
 */
private fun coverFliesBackMetadata(cover: CoverKey?, coversFly: () -> Boolean): Map<String, Any> = if (cover == null) {
    emptyMap()
} else {
    NavDisplay.popTransitionSpec { if (coversFly()) coverFliesBack() else fadeThrough() } +
        NavDisplay.predictivePopTransitionSpec { if (coversFly()) coverFliesBack() else predictiveBack() }
}

/** How long ending the setup waits at most for the area it opens in; then the app opens in the previous one. */
private const val START_AREA_TIMEOUT_MS = 1_000L

/** Fade through (Material): the old screen briefly fades out, the new one fades in with a delay and scales slightly from 0.92 to 1. */
private fun fadeThrough() = ContentTransform(
    targetContentEnter = fadeIn(tween(210, delayMillis = 90)) + scaleIn(tween(210, delayMillis = 90), initialScale = 0.92f),
    initialContentExit = fadeOut(tween(90)),
)


/**
 * The height below the pages (snackbar, mini player, bar) as insets that count as consumed. A state read only when someone
 * measures with the insets, so a change during the mini player's animation re-lays out instead of recomposing.
 */
@Stable
private class BelowPagesInsets : WindowInsets {
    var bottomPx by mutableIntStateOf(0)

    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getTop(density: Density) = 0
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getBottom(density: Density) = bottomPx
}
