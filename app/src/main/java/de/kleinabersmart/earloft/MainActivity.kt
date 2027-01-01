package de.kleinabersmart.earloft

import android.widget.Toast
import android.app.SearchManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarDuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.cast.CastVolumeIndicator
import de.kleinabersmart.earloft.notification.AppDeviceSyncNotifier
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync
import de.kleinabersmart.earloft.core.data.pairing.PairingCode
import de.kleinabersmart.earloft.core.data.setup.SetupState
import de.kleinabersmart.earloft.core.data.share.IncomingFeed
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.playback.EXTRA_OPEN_NOW_PLAYING
import de.kleinabersmart.earloft.core.playback.EXTRA_REQUEST_HOME_NETWORK
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.VoicePlay
import de.kleinabersmart.earloft.notification.AppNewContentNotifier
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.notification.NewEpisodeActionReceiver
import de.kleinabersmart.earloft.ui.spoken.BookLauncher
import de.kleinabersmart.earloft.ui.EarLoftApp
import de.kleinabersmart.earloft.ui.components.HolidayGreeting
import de.kleinabersmart.earloft.ui.components.LocalHoliday
import de.kleinabersmart.earloft.ui.components.LocalHolidayGreeting
import de.kleinabersmart.earloft.ui.components.SafeUriHandler
import de.kleinabersmart.earloft.ui.components.rememberHoliday
import de.kleinabersmart.earloft.ui.permission.AudioPermissionGate
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarViewModel
import de.kleinabersmart.earloft.ui.theme.LocalPlayerCoverColors
import de.kleinabersmart.earloft.ui.theme.ThemeMode
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.model.SpokenMode
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var libraryRefresher: LibraryRefresher
    @Inject lateinit var spokenRefresher: SpokenRefresher
    @Inject lateinit var podcastRefresher: PodcastRefresher
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var deviceSync: DeviceSync
    @Inject lateinit var downloadRepository: DownloadRepository

    @Inject lateinit var themeSettings: ThemeSettings

    /** Once a day the first holiday logo on screen plays its animation by itself. */
    private val holidayGreeting = HolidayGreeting { day -> themeSettings.claimHolidayGreeting(day) }

    @Inject lateinit var librarySettings: LibrarySettings

    @Inject lateinit var setupState: SetupState

    @Inject lateinit var playbackConnection: PlaybackConnection

    @Inject lateinit var bookLauncher: BookLauncher

    private val snackbarModel: SnackbarViewModel by viewModels()

    private val handledLaunches by lazy { HandledLaunches(applicationContext) }

    /** Opens the links of the app's texts; with the activity, so no new task is needed. */
    private val uriHandler by lazy { SafeUriHandler(this) }

    /** Tapping the notification of the playing music should always show the playback screen. */
    private var openNowPlaying by mutableStateOf(false)

    /** Tapping "Open on phone" on Android Auto's home network hint should ask right away, ignoring `askedThisProcess` (review5 P11). */
    private var requestHomeNetwork by mutableStateOf(false)

    /** Podcast address shared by another app (concept 13); the UI opens it as a preview. */
    private var sharedFeedUrl by mutableStateOf<String?>(null)

    /** The car's pairing code opened as `earloft://pair?…` link (concept 18.4a); the UI asks before sending. */
    private var pairingLink by mutableStateOf<String?>(null)

    /** Tap on the sync notification ([AppDeviceSyncNotifier]): Settings → Sync and backup → Sync between devices. */
    private var openDeviceSync by mutableStateOf(false)

    /** Tap on a new-content notification; only set once the area is stored (see [openNewContent]). */
    private var newContentTarget by mutableStateOf<NewContentTarget?>(null)

    /** Counts the intercepted volume keys while casting; every change shows [CastVolumeIndicator]. */
    private var castVolumePresses by mutableIntStateOf(0)

    /**
     * While casting, the volume keys change the cast device's volume and the app shows it itself: the
     * Pixel's system UI only sporadically shows its dialog for cast sessions. In the background the
     * system handles it. The app UI keeps the current [PlaybackConnection.state] connected while it is visible.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isCastVolumeKey(keyCode)) return super.onKeyDown(keyCode, event)
        playbackConnection.changeRemoteVolume(up = keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        castVolumePresses++
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        isCastVolumeKey(keyCode) || super.onKeyUp(keyCode, event)

    private fun isCastVolumeKey(keyCode: Int): Boolean =
        (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && playbackConnection.state.value.isRemote

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dropUnreadableExtras()
        if (intent.safeBooleanExtra(EXTRA_OPEN_NOW_PLAYING)) openNowPlaying = true
        if (intent.safeBooleanExtra(EXTRA_REQUEST_HOME_NETWORK)) requestHomeNetwork = true
        if (intent.safeBooleanExtra(AppDeviceSyncNotifier.EXTRA_OPEN_DEVICE_SYNC)) openDeviceSync = true
        playFromSearch(intent)
        playNewEpisode(intent)
        openSharedFeed(intent)
        openPairingLink(intent)
        openNewContent(NewContentTarget.from(intent))
    }

    /**
     * "Play" in the new-episode notification: play and show the playback screen. Goes through the app
     * so the mobile data prompt can appear; afterwards the notification disappears.
     */
    private fun playNewEpisode(intent: Intent) {
        if (intent.action != AppNewContentNotifier.ACTION_PLAY_EPISODE) return
        // Only from our own notification: MainActivity is exported, the alias isn't (review D30).
        if (intent.component?.className != AppNewContentNotifier.PLAY_ALIAS) return
        val bookId = intent.getLongExtra(NewEpisodeActionReceiver.EXTRA_BOOK_ID, -1).takeIf { it >= 0 } ?: return
        NotificationManagerCompat.from(this).cancel(AppNewContentNotifier.notificationId(SpokenMode.PODCASTS))
        lifecycleScope.launch {
            spokenSettings.setMode(SpokenMode.PODCASTS)
            if (bookLauncher.playAndAwait(bookId)) openNowPlaying = true
        }
    }

    /**
     * New music, episodes or books: first the area is selected (Home and Library switch to it), then
     * the UI opens Home or the page of the single album, podcast or book. The other way round, switching the
     * area would close the page that was just opened.
     */
    private fun openNewContent(target: NewContentTarget?) {
        if (target == null) return
        // Tap on a podcast widget: its page shows the sync like pull-to-refresh. Only here, not when restoring the state: that
        // would sync again after every rotation.
        if (target.refreshFeed) target.feedId?.let(podcastRefresher::refreshFeed)
        lifecycleScope.launch {
            spokenSettings.setMode(target.mode)
            newContentTarget = target
        }
    }

    /** Shared text or a link like `feed://…`: the address opens the preview as a trial subscription (concept 12.10, 13). */
    private fun openSharedFeed(intent: Intent) {
        val address = when (intent.action) {
            // EXTRA_TEXT is a CharSequence; formatted text (Spanned) would arrive as null via getStringExtra.
            Intent.ACTION_SEND -> intent.safeCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(IncomingFeed::fromText)
            Intent.ACTION_VIEW -> intent.dataString?.let(IncomingFeed::fromLink)
            else -> null
        }
        if (address != null) {
            sharedFeedUrl = address
        } else if (intent.action == Intent.ACTION_SEND) {
            // Shared to "Add podcast" without an address in it: say so instead of opening the app without a word (review4 T35).
            // The snackbar's view model collects from its creation on; at the first start the UI doesn't exist yet.
            snackbarModel.snackbars.show(getString(R.string.podcast_share_no_address), SnackbarDuration.Long)
        }
    }

    private fun openPairingLink(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW || !BuildConfig.CAR_PAIRING) return
        intent.dataString?.takeIf { PairingCode.parse(it) != null }?.let { pairingLink = it }
    }

    /**
     * System voice search ("Play … with EarLoft"): play and show the playback screen. Without results nothing plays (the queue
     * stays as it is) and a hint says so.
     */
    private fun playFromSearch(intent: Intent) {
        if (intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.safeStringExtra(SearchManager.QUERY).orEmpty()
        lifecycleScope.launch {
            val result = playbackConnection.playFromSearch(query)
            if (result == VoicePlay.PLAYING) {
                openNowPlaying = true
                return@launch
            }
            val text = when {
                query.isBlank() -> getString(R.string.voice_nothing_to_play)
                // Found, but not startable right now (offline, login expired): not "nothing found" (review5 8.12).
                result == VoicePlay.NOT_PLAYABLE -> getString(R.string.voice_found_not_playable, query)
                else -> getString(R.string.voice_nothing_found, query)
            }
            Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Syncs when the app is opened, only for the enabled areas; merely starting the process (background jobs,
     * watch) syncs nothing.
     */
    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            val areas = spokenSettings.areas.first()
            if (SpokenMode.MUSIC in areas) libraryRefresher.refreshQuick()
            spokenRefresher.refreshQuick(books = SpokenMode.BOOKS in areas, podcasts = SpokenMode.PODCASTS in areas)
            if (SpokenMode.PODCASTS in areas) podcastRefresher.refreshStale()
        }
        lifecycleScope.launch { downloadRepository.resumeOnAppOpened() }
        // Only with a connected account; picks up what other devices did meanwhile.
        deviceSync.onAppOpened()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        intent.dropUnreadableExtras()
        // Only on a fresh start: after recreation (rotation, process death) the intent is still on the activity. Whatever the
        // UI hasn't picked up by then (e.g. while asking for the permission) comes from the saved state.
        // From "Recents" the system redelivers the intent of the first start (play, voice search, shared
        // link); but that job was already done and must not run again. After an app update even the launcher does, without
        // either sign: then the launch ID tells (review4 8.4).
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0 && handledLaunches.claim(intent)) {
            openNowPlaying = intent.safeBooleanExtra(EXTRA_OPEN_NOW_PLAYING)
            requestHomeNetwork = intent.safeBooleanExtra(EXTRA_REQUEST_HOME_NETWORK)
            openDeviceSync = intent.safeBooleanExtra(AppDeviceSyncNotifier.EXTRA_OPEN_DEVICE_SYNC)
            playFromSearch(intent)
            playNewEpisode(intent)
            openSharedFeed(intent)
            openPairingLink(intent)
            openNewContent(NewContentTarget.from(intent))
        } else if (savedInstanceState != null) {
            openNowPlaying = savedInstanceState.getBoolean(STATE_OPEN_NOW_PLAYING)
            requestHomeNetwork = savedInstanceState.getBoolean(STATE_REQUEST_HOME_NETWORK)
            openDeviceSync = savedInstanceState.getBoolean(STATE_OPEN_DEVICE_SYNC)
            sharedFeedUrl = savedInstanceState.getString(STATE_SHARED_FEED)
            pairingLink = savedInstanceState.getString(STATE_PAIRING_LINK)
            newContentTarget = NewContentTarget.from(savedInstanceState.getBundle(STATE_NEW_CONTENT))
        }
        setContent {
            val themeMode by themeSettings.mode.collectAsStateWithLifecycle(initialValue = null)
            val systemColorsSetting by themeSettings.systemColors.collectAsStateWithLifecycle(initialValue = null)
            val holidayLogosSetting by themeSettings.holidayLogos.collectAsStateWithLifecycle(initialValue = null)
            val useLocalMedia by librarySettings.useLocalMedia.collectAsStateWithLifecycle(initialValue = null)
            val setupPending by setupState.pending.collectAsStateWithLifecycle(initialValue = null)
            // Until the settings are read (a few milliseconds; on first start until the backup has been
            // restored): draw nothing rather than briefly something wrong.
            val mode = themeMode ?: return@setContent
            val systemColors = systemColorsSetting ?: return@setContent
            val holidayLogos = holidayLogosSetting ?: return@setContent
            val localMedia = useLocalMedia ?: return@setContent
            val showSetup = setupPending ?: return@setContent
            val alwaysNavigationBar by themeSettings.alwaysShowNavigationBar.collectAsStateWithLifecycle(initialValue = true)
            val hideMiniPlayerOnScroll by themeSettings.hideMiniPlayerOnScroll.collectAsStateWithLifecycle(initialValue = true)
            val playerCoverColors by themeSettings.playerCoverColors.collectAsStateWithLifecycle(initialValue = true)

            val darkTheme = when (mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // System bar icons matching the app instead of the system.
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { darkTheme },
                )
                onDispose { }
            }

            EarLoftTheme(darkTheme = darkTheme, systemColors = systemColors) {
                Box(Modifier.fillMaxSize()) {
                    AudioPermissionGate(
                        enabled = localMedia,
                        onGranted = {
                            libraryRefresher.refreshNow()
                            // A voice search or a start from the car that failed for want of the permission plays now.
                            playbackConnection.retryFailedStart()
                        },
                        onSkip = { lifecycleScope.launch { librarySettings.setUseLocalMedia(false) } },
                    ) {
                        // Links from feeds and servers must never crash the app (review9 R9-2).
                        CompositionLocalProvider(
                            LocalPlayerCoverColors provides playerCoverColors,
                            LocalUriHandler provides uriHandler,
                            LocalHoliday provides rememberHoliday(holidayLogos),
                            LocalHolidayGreeting provides holidayGreeting,
                        ) {
                            EarLoftApp(
                                openNowPlaying = openNowPlaying,
                                onNowPlayingOpened = { openNowPlaying = false },
                                requestHomeNetwork = requestHomeNetwork,
                                onHomeNetworkRequested = { requestHomeNetwork = false },
                                openDeviceSync = openDeviceSync,
                                onDeviceSyncOpened = { openDeviceSync = false },
                                sharedFeedUrl = sharedFeedUrl,
                                onSharedFeedOpened = { sharedFeedUrl = null },
                                pairingLink = pairingLink,
                                onPairingLinkOpened = { pairingLink = null },
                                newContentTarget = newContentTarget,
                                onNewContentOpened = { newContentTarget = null },
                                alwaysShowNavigationBar = alwaysNavigationBar,
                                hideMiniPlayerOnScroll = hideMiniPlayerOnScroll,
                                showSetup = showSetup,
                                onSetupFinished = setupState::finish,
                            )
                        }
                    }
                    CastVolumeIndicator(
                        presses = castVolumePresses,
                        state = playbackConnection.state,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(16.dp),
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_OPEN_NOW_PLAYING, openNowPlaying)
        outState.putBoolean(STATE_REQUEST_HOME_NETWORK, requestHomeNetwork)
        outState.putBoolean(STATE_OPEN_DEVICE_SYNC, openDeviceSync)
        outState.putString(STATE_SHARED_FEED, sharedFeedUrl)
        outState.putString(STATE_PAIRING_LINK, pairingLink)
        outState.putBundle(STATE_NEW_CONTENT, newContentTarget?.toBundle())
    }

    private companion object {
        const val STATE_OPEN_NOW_PLAYING = "open_now_playing"
        const val STATE_REQUEST_HOME_NETWORK = "request_home_network"
        const val STATE_OPEN_DEVICE_SYNC = "open_device_sync"
        const val STATE_SHARED_FEED = "shared_feed"
        const val STATE_PAIRING_LINK = "pairing_link"
        const val STATE_NEW_CONTENT = "new_content"

        // Like the default values of enableEdgeToEdge (not public there).
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
