package de.kleinabersmart.earloft.core.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.ViewConfiguration
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import de.kleinabersmart.earloft.core.data.spoken.BookButtons
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlaybackPolicy
import de.kleinabersmart.earloft.core.data.repository.MobileStreaming
import de.kleinabersmart.earloft.core.data.repository.PlaybackSourceResolver
import de.kleinabersmart.earloft.core.data.repository.ResolvedPlayback
import de.kleinabersmart.earloft.core.data.repository.PlaybackStateRepository
import de.kleinabersmart.earloft.core.data.podcast.ChapterImages
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.spoken.AbsSessionReporter
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookPlaybackSource
import de.kleinabersmart.earloft.core.data.spoken.BookProgressSync
import de.kleinabersmart.earloft.core.data.spoken.PreparedBook
import de.kleinabersmart.earloft.core.data.spoken.SpokenEffectsRepository
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.di.LoggingExceptionHandler
import de.kleinabersmart.earloft.core.data.mix.MixRepository
import de.kleinabersmart.earloft.core.data.mix.MixSeed
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.source.ServerAddressRecovery
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.AutoSleepTimer
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import java.util.Optional
import javax.inject.Inject
import de.kleinabersmart.earloft.core.network.podcast.PODCAST_USER_AGENT

/**
 * Extra on the start intent of the session activity (tap on the notification or on the now-playing chip on
 * the watch face): the app should open the now playing view directly. Whoever doesn't know it starts normally.
 */
const val EXTRA_OPEN_NOW_PLAYING = "de.kleinabersmart.earloft.OPEN_NOW_PLAYING"

/**
 * Extra on the resolution intent of Android Auto's home network hint ([PhoneAction.HOME_NETWORK]): ask for the permission
 * immediately even if the app already asked once in this process, or open app settings if permanently denied (review5 P11).
 */
const val EXTRA_REQUEST_HOME_NETWORK = "de.kleinabersmart.earloft.REQUEST_HOME_NETWORK"

/** Playback service with a Media3 session (concept 7.1). */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject lateinit var sourceResolver: PlaybackSourceResolver
    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var queueLimitNotices: QueueLimitNotices
    @Inject lateinit var playbackFailures: PlaybackFailures
    @Inject lateinit var favoritesRepository: FavoritesRepository
    @Inject lateinit var artworkRepository: ArtworkRepository
    @Inject lateinit var playbackStateRepository: PlaybackStateRepository
    @Inject lateinit var queuePersistence: QueuePersistence
    @Inject lateinit var nowPlayingObservers: Set<@JvmSuppressWildcards NowPlayingObserver>
    @Inject lateinit var playbackPolicy: PlaybackPolicy
    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var streamCache: SimpleCache
    @Inject lateinit var mobileStreaming: MobileStreaming
    @Inject lateinit var replayGainSettings: ReplayGainSettings
    @Inject lateinit var endlessMixSettings: EndlessMixSettings
    @Inject lateinit var smartShuffler: SmartShuffler
    @Inject lateinit var mixRepository: MixRepository
    @Inject internal lateinit var libraryRemovals: LibraryRemovals
    @Inject lateinit var sessionPlayerFactory: Optional<SessionPlayerFactory>
    @Inject lateinit var carHintTarget: Optional<CarHintTarget>
    @Inject lateinit var sleepTimer: SleepTimer
    @Inject lateinit var bookRepository: BookRepository
    @Inject lateinit var bookProgressSync: BookProgressSync
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var spokenEffects: SpokenEffectsRepository
    @Inject lateinit var statsRepository: StatsRepository
    @Inject lateinit var absSessionReporter: AbsSessionReporter
    @Inject lateinit var bookPlaybackSource: BookPlaybackSource
    @Inject lateinit var continueListening: ContinueListening
    @Inject lateinit var bookCovers: BookCovers
    @Inject lateinit var podcastRepository: PodcastRepository
    @Inject lateinit var chapterImages: ChapterImages
    @Inject lateinit var servicePlayer: ServicePlayer
    @Inject lateinit var playingSources: PlayingSources
    @Inject lateinit var audioEffectSession: AudioEffectSession
    @Inject internal lateinit var browseTree: BrowseTree
    @Inject internal lateinit var podcastBrowse: PodcastBrowse
    @Inject internal lateinit var browseChanges: BrowseChanges
    @Inject internal lateinit var phoneActionHints: PhoneActionHints
    @Inject lateinit var phoneActionResolutions: PhoneActionResolutions
    @Inject lateinit var dataSources: DataSourceRegistry
    @Inject lateinit var addressRecovery: ServerAddressRecovery
    @Inject lateinit var deviceSync: DeviceSync

    /** For database work that may outlive the service (only suspending DataStore/Room calls). */
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope

    /** For player access (main thread). */
    private val mainScope = MainScope() + LoggingExceptionHandler
    private var restoreJob: Job? = null

    /**
     * Completed once [restoreQueue] has read the saved state and set it (or left it), or once it waits for a cast session the app
     * reattached to and the receiver reported its titles, at most [RECEIVER_QUEUE_WAIT_MS]: resuming playback (media button,
     * Android Auto) doesn't need to wait the full [REJOIN_WAIT_MS] for an empty receiver, but shouldn't replace the receiver's
     * queue reported a moment later either (review5 P15).
     */
    private val restoreSettled = CompletableDeferred<Unit>()

    private var session: MediaLibrarySession? = null
    private var sessionMix: SessionMix? = null
    private var phoneActions: PhoneActionPresenter? = null

    /** Whether Android Auto or Android Automotive is connected to the session. */
    private val carConnected = MutableStateFlow(false)

    private lateinit var playTracker: PlayTracker
    private lateinit var bookListener: BookPlaybackListener
    private var sessionPlayer: SpokenAwarePlayer? = null
    private var shakeDetector: ShakeDetector? = null
    private var autoSleepStart: AutoSleepStart? = null
    private var audioEffects: SpokenAudioEffects? = null

    /** Name of the current chapter for notification and widget; `null` without chapters. */
    private var chapterTitle: String? = null
    private var chapterArt: Uri? = null

    /** The loaded book or episode has chapters; together with [bookButtons] this determines the buttons ([bindFavoriteButton]). */
    private var hasChapters = false
    private var bookButtons = BookButtons.SEEK
    private var updateButtons: (() -> Unit)? = null
    private var streamPreloader: StreamPreloader? = null
    private var remoteQueueGap: RemoteQueueGap? = null
    private val replayGain = ReplayGainProcessor()

    override fun onCreate() {
        super.onCreate()
        // earloft://song/<id> → file, content:// or stream (concept 7.2). Streams go through the
        // shared OkHttpClient (auth) and an LRU cache keyed by the sourceUid.
        // Own user agent: some podcast hosters reject OkHttp's with 403 (downloads already send it).
        // no-store: the stream cache below already holds the audio; without it a stream starting at 0 (answered with
        // 200) ran through the shared HTTP cache as well and pushed covers and images out of it (review2 J8).
        fun cachedStreams(httpFactory: OkHttpDataSource.Factory, network: (DataSource.Factory) -> DataSource.Factory = { it }) = CacheDataSource.Factory()
            .setCache(streamCache)
            .setUpstreamDataSourceFactory(
                network(httpFactory.setUserAgent(PODCAST_USER_AGENT).setCacheControl(CacheControl.Builder().noStore().build())),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        // Only song streams reject API answers (Subsonic errors come as JSON/XML with 200); books and episodes are
        // played whatever type their host declares.
        val streamFactory = cachedStreams(OkHttpDataSource.Factory(okHttpClient).setContentTypePredicate(::isPlayableContentType))
        // Episodes stay with the version of the file they were started with (advertising inserted by the server).
        val episodeStreams = EpisodeStreams(streamCache)
        val spokenStreamFactory = EpisodeStreamSource.Factory(
            episodeStreams,
            cachedStreams(OkHttpDataSource.Factory(okHttpClient)) { PinnedStreamSource.Factory(episodeStreams, it) },
        )
        val sourceHealth = SourceHealth()
        val dataSourceFactory = SongDataSource.Factory(
            DefaultDataSource.Factory(this, streamFactory),
            sourceResolver,
            sourceHealth,
            getString(R.string.song_unavailable),
            replayGain::onSourceResolved,
            playingSources::record,
            streamCache::isFullyCached,
            recoverAddress = { sourceId -> dataSources[sourceId]?.let { addressRecovery.recover(it) } != null },
            passThrough = DefaultDataSource.Factory(this, spokenStreamFactory),
        )
        // The processor chain itself counts the time saved by skipping silence (statistics, SkippedSilence).
        val skippedSilence = SkippedSilence()
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = ReplayGainAudioSink(
                SilenceRateAudioSink(
                    DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        .setAudioProcessorChain(
                            CountingAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(replayGain), skippedSilence),
                        )
                        .build(),
                    skippedSilence,
                ),
                replayGain,
            )
        }
        val localPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttributes(C.AUDIO_CONTENT_TYPE_MUSIC), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // Watch: not over the speaker; Wear OS offers the Bluetooth output instead (Wear concept 9).
            .setSuppressPlaybackOnUnsuitableOutput(playbackPolicy.requireSuitableOutput)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        // First listener of the player: a new queue has its (smart) order before anyone else looks at the timeline.
        val shuffleArranger = ShuffleArranger(
            localPlayer,
            smartShuffler::order,
            smartShuffler::isReady,
            smartShuffler::describe,
            restoredOrder = queuePersistence::takeRestoredOrder,
        )
        shuffleArranger.attach()
        mainScope.launch {
            smartShuffler.awaitReady()
            shuffleArranger.onReady()
        }
        localPlayer.addListener(
            SourceErrorRecovery(
                localPlayer,
                mainScope,
                dropUnreadableStream = { songId -> withContext(Dispatchers.IO) { streamCache.dropUnreadableStream(songId, sourceHealth) } },
                canStream = { playbackPolicy.allowStreaming && hasNetwork() },
                isOnDevice = { songId -> withContext(Dispatchers.IO) { sourceResolver.candidates(songId).any(::playsWithoutNetwork) } },
                needsUser = { item, error -> phoneActionHints.forError(item, error) != null },
                connectionReturns = { connectionReturns(this) },
                isAudioFree = { isAudioFree(this) },
                onPlaying = playbackFailures::clear,
                onFailure = ::onPlaybackFailure,
            ),
        )
        audioEffectSession.attach(this, localPlayer)
        val audioEffects = SpokenAudioEffects(localPlayer).also { this.audioEffects = it }
        // Watch: no streams, so nothing to preload.
        if (playbackPolicy.allowStreaming) {
            streamPreloader = StreamPreloader(
                localPlayer,
                streamFactory::createDataSourceForDownloading,
                sourceResolver::candidates,
                isMetered = mobileStreaming::isMetered,
                scope = mainScope,
                isFullyCached = streamCache::isFullyCached,
            ).also(localPlayer::addListener)
        }
        localPlayer.addListener(
            WakeModeListener(localPlayer, playbackPolicy.allowStreaming, mainScope) { songId ->
                sourceResolver.candidates(songId).firstOrNull()?.location is PlaybackLocation.LocalFile
            },
        )
        localPlayer.addListener(ContentTypeListener(localPlayer))
        localPlayer.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                replayGain.shuffleEnabled = shuffleModeEnabled
            }
        })

        // Phone: cast-capable player around the ExoPlayer; listening history and queue follow whichever player is active.
        val factory = sessionPlayerFactory.orElse(null)
        val player = factory?.create(this, localPlayer) ?: localPlayer
        remoteQueueGap = RemoteQueueGap(player, mainScope) { triggerNotificationUpdate() }.also(player::addListener)
        playTracker = PlayTracker(player) { songId, playedAt, listenedMs ->
            applicationScope.launch { playbackStateRepository.recordPlay(songId, playedAt, listenedMs) }
        }
        player.addListener(playTracker)
        player.addListener(PersistenceListener(player))
        // While casting the player only holds the receiver's window: the whole music queue is saved from the factory.
        SessionQueues(queuePersistence, factory, applicationScope, smartShuffler).attach(player)
        bindEndlessMix(player, factory)
        bookListener = BookPlaybackListener(
            player, bookRepository, bookProgressSync, spokenSettings, statsRepository, absSessionReporter, mainScope, applicationScope,
            onEpisodeEnded = { endedId -> continueWithNextEpisode(player, endedId) },
            onRemoteOutro = { episodeId -> leaveOutro(player, episodeId) },
            onChapterChanged = { chapter ->
                chapterTitle = chapter?.let { it.title.ifBlank { getString(R.string.spoken_chapter_number, it.index + 1) } }
                chapterArt = chapter?.imageUrl?.let { image ->
                    player.currentMediaItem?.bookId?.let { CoverProvider.queueChapterImageUri(it, ChapterImages.keyOf(image)) }
                }
                sessionPlayer?.showChapter(chapterTitle, chapterArt)
                if (!player.awaitsRemoteQueue) notifyObservers(nowPlayingOf(player))
                // Chapter buttons only if the book has chapters (M4); without chapters the seek buttons stay.
                if ((chapter != null) != hasChapters) {
                    hasChapters = chapter != null
                    updateButtons?.invoke()
                }
            },
            effects = spokenEffects,
            // A cast receiver plays without effects; the local player keeps them until playing locally again.
            applyAudio = audioEffects::apply,
            skippedSilenceMs = skippedSilence::drainMs,
            seekOutsideWindow = { bookId, trackIndex, offsetMs -> loadBookWindow(player, factory, bookId, trackIndex, offsetMs) },
            // Main thread like the window load itself: an active job has not set its items yet.
            cancelWindowLoad = { bookWindowJob?.takeIf { it.isActive }?.let { it.cancel(); true } ?: false },
            adoptFileChapters = podcastRepository::adoptFileChapters,
        )
        player.addListener(bookListener)
        servicePlayer.attach(player) { bookId, playNext -> markFinished(player, bookId, playNext) }
        sleepTimer.attach(player.asSleepTimerTarget(spot = bookListener::sleepSpot, rewind = bookListener::rewindHeard))
        bindShakeToExtend(player)
        bindAutoSleepTimer(player)
        mainScope.launch {
            merge(libraryRemovals.removals, libraryRepository.disabledSources().switchedOff()).collect { removeMissingSongs(player) }
        }
        mainScope.launch {
            combine(replayGainSettings.mode, replayGainSettings.preAmpDb, ::Pair)
                .collect { (mode, preAmpDb) -> replayGain.setSettings(mode, preAmpDb) }
        }

        // Headphones: double click or "next" to the next chapter; for episodes without a further chapter to the next episode. The
        // chapter buttons in the notification and Auto make the same jumps (M4).
        val nextChapter = {
            if (!bookListener.skipChapter(forward = true)) player.currentMediaItem?.takeIf { it.isEpisode }?.bookId?.let { skipToNextEpisode(player, it) }
        }
        val previousChapter = { if (!bookListener.skipChapter(forward = false)) player.seekToPrevious() }
        // Books and episodes have their own configurable skip distances, see SpokenAwarePlayer; the media buttons act on it.
        val (sessionPlayer, mediaButtons) = spokenControls(
            player,
            handler = Handler(Looper.getMainLooper()),
            doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
            next = nextChapter,
            previous = previousChapter,
        )
        this.sessionPlayer = sessionPlayer
        sessionPlayer.showChapter(chapterTitle, chapterArt)
        sessionPlayer.bookSeek = bookListener::seekBy
        sessionPlayer.bookStart = { bookListener.seekToTrack(0, 0) }
        sessionPlayer.appendToEnd = shuffleArranger::appendingToEnd
        // Android Auto shows the session's queue: also the episodes after the current one, which the player doesn't hold yet.
        val queuedPlayer = UpcomingEpisodesPlayer(sessionPlayer) { bookId -> playQueuedEpisode(player, bookId) }
        bindUpcomingEpisodes(player, queuedPlayer)
        // A refused start keeps the queue; the `play` sent with it must not resume that.
        val guardedPlayer = RefusedStartPlayer(queuedPlayer)
        val callback = LibrarySessionCallback(
            this, libraryRepository, favoritesRepository, queuePersistence, bookPlaybackSource, browseTree, continueListening, factory, mainScope,
            mediaButtons = mediaButtons,
            onChapterButton = { forward -> if (forward) nextChapter() else previousChapter() },
            onStartMix = { sessionMix?.start() },
            onRootBrowsed = { phoneActions?.onRootBrowsed() },
            onSpokenNotPlayable = { bookId -> phoneActions?.onSpokenNotPlayable(bookId) },
            onCarDisconnected = {
                phoneActions?.onCarDisconnected()
                // Another one (the projection and its browser) may still be connected; the list is up to date only afterwards.
                mainScope.launch { carConnected.value = session?.let { SessionPhoneActionSink(it).carConnected } == true }
            },
            onCarConnected = {
                autoSleepStart?.onCarConnected()
                carConnected.value = true
            },
            onSeekBookTrack = { trackIndex, positionMs -> bookListener.seekToTrack(trackIndex, positionMs) },
            // Only the phone's own player has the shuffle order; the cast receiver plays its list in order.
            onMoveInPlayOrder = { index, target ->
                player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE && shuffleArranger.moveInPlayOrder(index, target)
            },
            onQueueLimited = queueLimitNotices::post,
            refusedStarts = guardedPlayer,
            smartShuffler = smartShuffler,
            onMediaConnected = deviceSync::onMediaConnected,
            beforeResumption = {
                deviceSync.pullForPlayback()
                bookListener.adoptForeignState()
            },
        ) {
            awaitResumable(player, RECEIVER_QUEUE_WAIT_MS, rejoined = { factory?.justRejoined() == true }) { restoreSettled.await() }
        }
        // Before the first playback: the media card and lock screen load the cover via the CoverProvider.
        callback.grantSystemUiCoverAccess()
        session = MediaLibrarySession.Builder(this, guardedPlayer, callback)
            .setCommandButtonsForMediaItems(sourceCommandButtons(this))
            .setBitmapLoader(CacheBitmapLoader(ArtworkBitmapLoader(this, artworkRepository, bookCovers, chapterImages, mainScope)))
            .apply { sessionActivity()?.let { setSessionActivity(it) } }
            .build()
            .also { built -> guardedPlayer.currentRequester = { built.controllerForCurrentRequest } }

        session?.let { sessionMix = sessionMixOf(player, factory, it) }
        session?.let {
            val defaultResolution = appLaunch()
            val homeNetworkResolution = appLaunch(APP_LAUNCH_HOME_NETWORK_REQUEST, EXTRA_REQUEST_HOME_NETWORK)
            val onThisDevice = carHintTarget.isPresent
            phoneActions = PhoneActionPresenter(this, SessionPhoneActionSink(it), player, phoneActionHints, mainScope, onThisDevice) { action ->
                if (action == PhoneAction.HOME_NETWORK) homeNetworkResolution else defaultResolution
            }.also(player::addListener)
            // Clear a stuck car hint from onSpokenNotPlayable once a permission is granted or an ABS sign-in completes (review5 P12).
            mainScope.launch {
                phoneActionResolutions.resolved.collect { phoneActions?.onCauseMayBeResolved() }
            }
            mainScope.launch {
                phoneActionHints.serversWithoutKey.distinctUntilChanged().drop(1).collect { phoneActions?.onCauseMayBeResolved() }
            }
        }
        session?.let { bindFavoriteButton(sessionPlayer, it) }
        session?.let { notifyAreaChanges(it) }
        restoreQueue(player)
        session?.let { notifyContentChanges(it, player) }
        session?.let { notifyLibraryChanges(it) }
    }

    /**
     * "Keep playing endlessly": a mix at the end of the queue ([EndlessMix]), on the active player (also while casting). Without a network
     * only from downloaded and local content, otherwise playback would end at the first unplayable title (review V9).
     */
    private fun bindEndlessMix(player: Player, factory: SessionPlayerFactory?) {
        var enabled = false
        val endlessMix = EndlessMix(
            player,
            { enabled },
            { songId -> mixRepository.mix(MixSeed.Song(songId), offlineOnly = mixOfflineOnly()) },
            factory,
            mainScope,
        )
        player.addListener(endlessMix)
        mainScope.launch {
            endlessMixSettings.enabled.distinctUntilChanged().collect {
                enabled = it
                endlessMix.check()
            }
        }
    }

    /**
     * "Start mix" next to the heart ([ACTION_START_MIX]). Without a network only from downloaded and local content, as with the endless
     * mix; server suggestions get [SESSION_MIX_SERVER_TIMEOUT_MS] so the button answers within two seconds (car app quality DR-1).
     * An empty or failed mix is reported as a non-fatal error, which Android Auto shows as a message. On the watch only from what is
     * on it ([mixOfflineOnly]).
     */
    private fun sessionMixOf(player: Player, factory: SessionPlayerFactory?, session: MediaLibrarySession) = SessionMix(
        player,
        { songId ->
            mixRepository.mix(MixSeed.Song(songId), offlineOnly = mixOfflineOnly(), serverTimeoutMs = SESSION_MIX_SERVER_TIMEOUT_MS)
        },
        factory,
        mainScope,
    ) { failure ->
        val message = getString(if (failure == SessionMix.Failure.EMPTY) R.string.mix_empty else R.string.mix_failed)
        session.sendError(SessionError(SessionError.ERROR_UNKNOWN, message))
    }

    /**
     * A mix only from downloaded and local songs, without server suggestions: without a network, and always where nothing is streamed
     * (the watch plays only what was loaded onto it, Wear concept 7.3).
     */
    private fun mixOfflineOnly(): Boolean = !playbackPolicy.allowStreaming || !hasInternet()

    /**
     * A title could not be played: the app says so ([PlaybackFailures]). In the car a skipped title is named in a message; if playback
     * stopped, the car shows the player's error itself.
     */
    private fun onPlaybackFailure(failure: PlaybackFailure) {
        playbackFailures.post(failure)
        val session = session ?: return
        if (!failure.stopped && carConnected.value) {
            session.sendError(SessionError(SessionError.ERROR_UNKNOWN, failure.message(resources)))
        }
    }

    /** A file on the device, or a stream that is completely in the cache. */
    private fun playsWithoutNetwork(playback: ResolvedPlayback): Boolean = when (val location = playback.location) {
        is PlaybackLocation.LocalFile -> true
        is PlaybackLocation.Remote -> streamCache.isFullyCached(location.cacheKey)
    }

    /** Any network; unlike [hasInternet] also the Wi-Fi at home without internet, where the own server still answers. */
    private fun hasNetwork(): Boolean = getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    /** A network with validated internet access (not merely connected, e.g. Wi-Fi without captive portal sign-in). */
    private fun hasInternet(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * "Recent" and the continue-listening folders change with what's playing. Android Auto remembers every answer until the next
     * notification: a query right after the service started (before the restored queue) would otherwise stay empty.
     */
    private fun notifyContentChanges(session: MediaLibrarySession, player: Player) {
        fun notifyAll() {
            for (id in CONTENT_FOLDERS) session.notifyChildrenChanged(id, Int.MAX_VALUE, null)
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = notifyAll()
        })
        restoreJob?.invokeOnCompletion { mainScope.launch { notifyAll() } }
    }

    /** Folders of the browse tree that change while a car is connected: favorites, playlists, books, downloads … ([BrowseChanges]). */
    private fun notifyLibraryChanges(session: MediaLibrarySession) {
        mainScope.launch {
            carConnected.whileConnected { browseChanges.folders() }.collect { folders ->
                for (id in folders) session.notifyChildrenChanged(id, Int.MAX_VALUE, null)
            }
        }
    }

    /**
     * Areas toggled: the root tabs and "Recent" change. Android Auto then reloads them
     * (whether immediately or only on the next connection is up to Auto).
     */
    private fun notifyAreaChanges(session: MediaLibrarySession) {
        mainScope.launch {
            spokenSettings.areas.distinctUntilChanged().drop(1).collect { areas ->
                session.notifyChildrenChanged(MediaIds.ROOT, rootFolders(areas).size, null)
                session.notifyChildrenChanged(MediaIds.HOME, browseTree.children(MediaIds.HOME)?.size ?: 0, null)
            }
        }
    }

    /**
     * Episode by episode (concept 12.4): when a podcast episode ends, the next one is only loaded now. If something else was
     * started in the meantime, that stays.
     */
    private fun continueWithNextEpisode(player: Player, endedId: Long) {
        mainScope.launch {
            val prepared = prepareNextAfter(endedId) ?: return@launch
            val stillWaiting = when (player.playbackState) {
                Player.STATE_ENDED -> player.currentMediaItem?.bookId == endedId
                // Cast: the receiver stands still after the end and has usually already unloaded the episode.
                Player.STATE_IDLE -> player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE &&
                    player.currentMediaItem?.bookId.let { it == null || it == endedId }
                else -> false
            }
            if (stillWaiting && canPlay(prepared)) {
                // The end was no end of listening: the automatic sleep timer doesn't start again for the episode that follows.
                autoSleepStart?.followsOn()
                player.playBook(prepared)
            }
        }
    }

    /**
     * While casting, [episodeId] reached its outro and is still playing: the next episode replaces it; without one (nothing
     * follows, auto-play off, not castable) the receiver pauses.
     */
    private fun leaveOutro(player: Player, episodeId: Long) {
        mainScope.launch {
            val prepared = prepareNextAfter(episodeId)
            // Something else was started or playback was paused (sleep timer) in the meantime: that stays.
            if (player.currentMediaItem?.bookId != episodeId || !player.playWhenReady) return@launch
            if (prepared != null && canPlay(prepared)) {
                autoSleepStart?.followsOn()
                player.playBook(prepared)
            } else {
                player.pause()
            }
        }
    }

    /** The episode that follows [endedId] by itself, ready to play; `null` if nothing follows or auto-play is off. */
    private suspend fun prepareNextAfter(endedId: Long): PreparedBook? = withContext(Dispatchers.IO) {
        continueListening.nextAfter(endedId)?.let { next ->
            continueListening.started(next)
            bookPlaybackSource.prepare(next)
        }
    }

    /**
     * Whether the current player can play [prepared] ([SessionPlayerFactory.canPlaySpoken]): a cast receiver that can't load the
     * episode would drop it after 20 s and end the session; this way the factory says why at once and what is loaded stays.
     */
    private fun canPlay(prepared: PreparedBook): Boolean = sessionPlayerFactory.orElse(null).canPlay(prepared)

    /**
     * The app's episode queue for the session's queue ([UpcomingEpisodesPlayer]), only while an episode is loaded: the row combines all
     * episodes with all progress every 15 s during playback. Only a changed order or title changes the queue, progress doesn't.
     */
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun bindUpcomingEpisodes(player: Player, queuedPlayer: UpcomingEpisodesPlayer) {
        mainScope.launch {
            currentItemMatches(player) { it.isSpoken && it.isEpisode }
                .flatMapLatest { episode ->
                    if (!episode) {
                        flowOf(emptyList())
                    } else {
                        continueListening.episodes
                            .distinctUntilChangedBy { episodes -> episodes.map { it.book.id to it.book.title } }
                            .map { episodes -> podcastBrowse.episodeItems(episodes) }
                    }
                }
                .collect { queuedPlayer.upcoming = it }
        }
    }

    /**
     * An episode chosen in the session's queue ([UpcomingEpisodesPlayer], Android Auto): it plays as if started from the app's queue and
     * moves to the front. If it can't be loaded, the car says so as for a tap in the browse tree.
     */
    private fun playQueuedEpisode(player: Player, bookId: Long) {
        mainScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                continueListening.started(bookId)
                bookPlaybackSource.prepare(bookId)
            }
            when {
                prepared == null -> phoneActions?.onSpokenNotPlayable(bookId)
                canPlay(prepared) -> player.playBook(prepared)
            }
        }
    }

    /**
     * Headphone button without a further chapter: the next episode of the queue, like "Next episode" in the player
     * (independent of auto-play); it plays if the previous one was playing.
     */
    private fun skipToNextEpisode(player: Player, currentId: Long, autoPlay: Boolean = player.playWhenReady, orElse: () -> Unit = {}) {
        mainScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                continueListening.next(currentId)?.let { next ->
                    continueListening.started(next)
                    bookPlaybackSource.prepare(next)
                }
            }
            // Something else was started in the meantime: keep it.
            if (player.currentMediaItem?.bookId != currentId) return@launch
            // Not castable: the factory has said why, and the loaded episode stays as if there were no next one ("Mark as played"
            // pauses it then).
            if (prepared != null && canPlay(prepared)) player.playBook(prepared, autoPlay = autoPlay) else orElse()
        }
    }

    /**
     * "Mark as played" for the loaded book or episode ([ServicePlayer.markFinished]): set the state to finished, then
     * pause, or with [playNext] play the next episode of the queue (pause as well if there is no next one).
     */
    private fun markFinished(player: Player, bookId: Long, playNext: Boolean): Boolean {
        if (!bookListener.markFinished(bookId)) return false
        if (playNext && player.currentMediaItem?.isEpisode == true) {
            skipToNextEpisode(player, bookId, autoPlay = true, orElse = player::pause)
        } else {
            player.pause()
        }
        return true
    }

    /**
     * Shaking extends the sleep timer ([SleepTimer.extend]): the sensor only runs while the timer allows it
     * (shortly before and after expiry), the setting is on and a book or episode is loaded. A short vibration
     * confirms it.
     */
    private fun bindShakeToExtend(player: Player) {
        if (!playbackPolicy.shakeToExtendSleepTimer) return
        val detector = ShakeDetector(this) {
            if (player.currentMediaItem?.isSpoken == true && sleepTimer.extend()) confirmShake()
        }.also { shakeDetector = it }
        mainScope.launch {
            // The kind of the current item counts too: switching from music to a book while the window is open starts the sensor
            // (review4 T15).
            combine(sleepTimer.shakeWindow, spokenSettings.shakeToExtend, currentItemMatches(player) { it.isSpoken }) { window, enabled, spoken ->
                window && enabled && spoken
            }
                .distinctUntilChanged()
                .collect { listen -> if (listen) detector.start() else detector.stop() }
        }
    }

    /**
     * The automatic sleep timer ([AutoSleepStart]): a book or episode that starts playing within the chosen window starts the timer.
     * The watch never turns it on (no setting there), so its default stays off. Not in the car (Android Auto, Automotive).
     */
    private fun bindAutoSleepTimer(player: Player) {
        var settings = AutoSleepTimer()
        mainScope.launch { spokenSettings.autoSleepTimer.collect { settings = it } }
        val autoStart = AutoSleepStart(
            settings = { settings },
            minuteOfDay = { LocalTime.now().let { it.hour * MINUTES_PER_HOUR + it.minute } },
            timerRunning = { sleepTimer.state.value != null },
            start = sleepTimer::start,
            cancel = sleepTimer::cancel,
            inCar = { session?.let { SessionPhoneActionSink(it).carConnected } == true },
        ).also { autoSleepStart = it }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                // A playback error leaves playWhenReady on but the player idle: that is an end, so the next episode is a new start.
                // So is the end of a book or episode (playWhenReady stays on there as well); only the episode that follows on by
                // itself is none ([continueWithNextEpisode]).
                // During the handover to a cast device the queue is briefly empty: no end of playback, so no new start either.
                val state = player.playbackState
                val spoken = player.currentMediaItem?.isSpoken == true && state != Player.STATE_IDLE && state != Player.STATE_ENDED
                autoStart.update(player.playWhenReady && (spoken || player.awaitsRemoteQueue))
            }
        })
    }

    private fun confirmShake() {
        @Suppress("DEPRECATION") // VibratorManager only from API 31; the default vibrator is enough for a short pulse.
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        vibrator.vibrate(VibrationEffect.createOneShot(SHAKE_VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /**
     * Heart next to the playback buttons (Android Auto, notification); shows the favorite state of the current song.
     * For books and episodes the seek buttons instead of ⏮/⏭; the arrow without a number because the
     * skip distance is configurable and Media3 doesn't have an icon for each. Books with chapters optionally get
     * ([BookButtons.CHAPTERS], `books_improvements.md` M4) chapter back/forward as the session's own commands instead.
     *
     * Via `setMediaButtonPreferences`, not `setCustomLayout`: only then does Media3 turn buttons with a player command
     * (seeking) into custom actions of the platform session. Otherwise they are missing from the system's media controls and from Android
     * Auto, which only see that session.
     */
    private fun bindFavoriteButton(player: SpokenAwarePlayer, session: MediaLibrarySession) {
        var favoriteJob: Job? = null
        fun update() {
            favoriteJob?.cancel()
            val songId = player.currentMediaItem?.songId
            val steps = player.currentSteps
            val item = player.currentMediaItem
            if (steps != null && bookButtons == BookButtons.CHAPTERS && item?.isEpisode == false && hasChapters) {
                session.setMediaButtonPreferences(
                    listOf(
                        CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                            .setDisplayName(getString(R.string.spoken_chapter_previous))
                            .setSessionCommand(SessionCommand(ACTION_CHAPTER_PREVIOUS, Bundle.EMPTY))
                            .setSlots(CommandButton.SLOT_BACK)
                            .build(),
                        CommandButton.Builder(CommandButton.ICON_NEXT)
                            .setDisplayName(getString(R.string.spoken_chapter_next))
                            .setSessionCommand(SessionCommand(ACTION_CHAPTER_NEXT, Bundle.EMPTY))
                            .setSlots(CommandButton.SLOT_FORWARD)
                            .build(),
                    ),
                )
                return
            }
            if (steps != null) {
                session.setMediaButtonPreferences(
                    listOf(
                        CommandButton.Builder(CommandButton.ICON_SKIP_BACK)
                            .setDisplayName(resources.getQuantityString(R.plurals.spoken_seek_back, steps.backSeconds, steps.backSeconds))
                            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                            .build(),
                        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD)
                            .setDisplayName(resources.getQuantityString(R.plurals.spoken_seek_forward, steps.forwardSeconds, steps.forwardSeconds))
                            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                            .build(),
                    ),
                )
                return
            }
            if (songId == null) {
                session.setMediaButtonPreferences(emptyList())
                return
            }
            favoriteJob = mainScope.launch {
                favoritesRepository.isFavorite(songId).collect { favorite ->
                    val button = CommandButton.Builder(if (favorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                        .setDisplayName(getString(if (favorite) R.string.favorite_remove else R.string.favorite_add))
                        .setSessionCommand(SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
                        .build()
                    val mix = CommandButton.Builder(CommandButton.ICON_RADIO)
                        .setDisplayName(getString(R.string.action_start_mix))
                        .setSessionCommand(SessionCommand(ACTION_START_MIX, Bundle.EMPTY))
                        .build()
                    session.setMediaButtonPreferences(listOf(button, mix))
                }
            }
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update()
        })
        mainScope.launch {
            combine(spokenSettings.bookSeek, spokenSettings.podcastSeek, spokenSettings.bookButtons, ::Triple).collect { (book, podcast, buttons) ->
                player.bookSteps = book
                player.podcastSteps = podcast
                bookButtons = buttons
                update()
            }
        }
        updateButtons = ::update
        update()
    }

    /**
     * Loads the last queue paused, so the app continues there after a restart.
     * If someone else has loaded something in the meantime (e.g. via [LibrarySessionCallback.onPlaybackResumption]),
     * that stays. Likewise if the app reattached to a running cast session on start: the
     * receiver only reports its queue shortly afterwards, and the saved one would otherwise replace it. If it was no longer
     * the same session, the app detaches again; then the saved queue does end up on the phone after all.
     */
    private fun restoreQueue(player: Player) {
        restoreJob = mainScope.launch {
            suspend fun taken(): Boolean =
                !awaitRejoin(player, RECEIVER_QUEUE_WAIT_MS, REJOIN_WAIT_MS) { restoreSettled.complete(Unit) } ||
                    player.mediaItemCount > 0
            // If a book or episode played last, it is loaded (paused) instead of the music queue.
            val lastBookId = queuePersistence.lastBookId()
            if (lastBookId != null) {
                // Without rewinding and without writing: this start isn't necessarily followed by playback.
                val prepared = withContext(Dispatchers.IO) { bookPlaybackSource.restore(lastBookId) }
                if (taken()) return@launch
                if (prepared != null) {
                    player.playBook(prepared, autoPlay = false, prepare = false)
                    prepared.pausedSinceMs?.let { bookListener.restoredPaused(lastBookId, it) }
                    return@launch
                }
            }
            val restored = queuePersistence.restore() ?: return@launch
            if (taken()) return@launch
            player.shuffleModeEnabled = restored.shuffle
            player.repeatMode = restored.repeatMode
            player.setMediaItems(restored.items, restored.startIndex, restored.startPositionMs)
        }.also { job -> job.invokeOnCompletion { restoreSettled.complete(Unit) } }
    }

    /** Removes titles from the queue whose song is no longer in the library (e.g. server removed or switched off), also the current one. */
    private suspend fun removeMissingSongs(player: Player) {
        val factory = sessionPlayerFactory.orElse(null)
        // While casting, titles held back by the factory count too.
        val queue = factory?.fullQueue() ?: (0 until player.mediaItemCount).map(player::getMediaItemAt)
        val songIds = queue.mapNotNull { it.songId }.distinct()
        if (songIds.isEmpty()) return
        val existing = libraryRepository.songs(songIds).mapTo(HashSet()) { it.id }
        val lookedUp = songIds.toHashSet()
        // Only the songs looked up: titles queued while waiting stay (review2 J37).
        val isMissing = { item: MediaItem -> item.songId.let { it != null && it in lookedUp && it !in existing } }
        val removeFromPlayer = {
            // Removed in runs of neighbors, because every removal saves the queue.
            var end = player.mediaItemCount
            for (index in player.mediaItemCount - 1 downTo -1) {
                if (index >= 0 && isMissing(player.getMediaItemAt(index))) continue
                if (index + 1 < end) player.removeMediaItems(index + 1, end)
                end = index
            }
        }
        if (factory != null) factory.removeMissing(isMissing, removeFromPlayer) else removeFromPlayer()
    }

    /**
     * While casting, the player holds only a window of a book with many files ([SessionPlayerFactory.maxQueueSize]); a jump to a file
     * outside of it loads a window starting there, as when the book was started (review4 T11). The receiver pauses briefly for that.
     * The items come from the database (`rebuild`, without asking the server), the rest goes to the factory's reserve again.
     */
    private fun loadBookWindow(player: Player, factory: SessionPlayerFactory?, bookId: Long, trackIndex: Int, offsetMs: Long): Boolean {
        factory ?: return false
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return false
        bookWindowJob?.cancel()
        bookWindowJob = mainScope.launch {
            val prepared = withContext(Dispatchers.IO) { bookPlaybackSource.rebuild(bookId) } ?: return@launch
            // Meanwhile something else was started or casting ended.
            if (player.currentMediaItem?.bookId != bookId || player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) {
                return@launch
            }
            val items = prepared.toMediaItems()
            if (trackIndex !in items.indices) return@launch
            val window = queueWindow(items, trackIndex, factory.maxQueueSize(player), shuffle = false)
            factory.onQueueReplaced(window.before, window.after)
            player.setMediaItems(window.items, window.startIndex, offsetMs)
        }
        return true
    }

    private var bookWindowJob: Job? = null

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** A play key gets the service into the foreground before it is handled ([enterForegroundForPlayKey]). */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = session
        val entered = intent?.isPlayKey() == true && session != null && enterForegroundForPlayKey(session)
        val result = super.onStartCommand(intent, flags, startId)
        if (entered) {
            mainScope.launch {
                delay(PLAY_KEY_TIMEOUT_MS)
                // Nothing to resume or the start was refused: Media3 decides again whether to stay in the foreground.
                if (!session.player.playWhenReady) triggerNotificationUpdate()
            }
        }
        return result
    }

    /** Between two episodes on the cast receiver the service stays in the foreground ([RemoteQueueGap]). */
    override fun onUpdateNotificationAsync(session: MediaSession, startInForegroundRequired: Boolean): ListenableFuture<Void?> =
        if (remoteQueueGap?.holdsNotification == true) {
            Futures.immediateFuture(null)
        } else {
            super.onUpdateNotificationAsync(session, startInForegroundRequired)
        }

    /**
     * Swiping the app away ends paused playback on the phone. Not while casting: stopping would release the cast player and
     * with it end the session on the receiver, and the app could not rejoin it later; the session and the notification stay,
     * as one knows it from cast apps (review4 T14).
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val casting = session?.player?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        if (!isPlaybackOngoing && !casting) pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        audioEffectSession.close(this)
        streamPreloader?.release()
        shakeDetector?.stop()
        audioEffects?.release()
        sleepTimer.detach()
        servicePlayer.detach()
        session?.let { session ->
            playTracker.finishCurrent()
            bookListener.finish()
            // With a book in the player, its file and position would otherwise end up in the music queue's state.
            if (session.player.currentMediaItem?.isSpoken != true) saveMusicPosition(session.player)
            session.player.release()
            session.release()
            sessionPlayerFactory.orElse(null)?.release()
        }
        session = null
        notifyObservers(null)
        mainScope.cancel()
        super.onDestroy()
    }

    private fun sessionActivity(): PendingIntent? {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        // SINGLE_TOP: if the app is already open, the activity receives the intent via onNewIntent instead of losing it.
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_OPEN_NOW_PLAYING, true)
        return PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Opens the app as it is (resolution of a hint in the car, [PhoneActionPresenter]): the start page or what was open. In the car app,
     * which has no launcher activity, its settings ([CarHintTarget]).
     */
    private fun appLaunch(requestCode: Int = APP_LAUNCH_REQUEST, extra: String? = null): PendingIntent? {
        val launchIntent = carHintTarget.orElse(null)?.intent(this)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: packageManager.getLaunchIntentForPackage(packageName)
            ?: return null
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (extra != null) launchIntent.putExtra(extra, true)
        return PendingIntent.getActivity(this, requestCode, launchIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun notifyObservers(nowPlaying: NowPlaying?) {
        nowPlayingObservers.forEach { it.onNowPlayingChanged(nowPlaying) }
    }

    /**
     * During playback Media3 keeps the CPU awake; with [C.WAKE_MODE_NETWORK] also the Wi-Fi (high-perf lock), which only
     * streams need. The watch never streams, and neither do books and episodes from files. Songs (`earloft://song/…`) are only
     * resolved on load; for them [playsLocally] asks where the current and the next one (Media3 loads it ahead) would come
     * from – a downloaded or device album with the display off no longer holds the Wi-Fi for hours (review G9).
     */
    private class WakeModeListener(
        private val player: ExoPlayer,
        private val allowStreaming: Boolean,
        private val scope: CoroutineScope,
        private val playsLocally: suspend (songId: Long) -> Boolean,
    ) : Player.Listener {
        private var currentMode = C.WAKE_MODE_LOCAL
        private var check: Job? = null

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = update()

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update()

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = update()

        override fun onRepeatModeChanged(repeatMode: Int) = update()

        private fun update() {
            check?.cancel()
            if (!allowStreaming) return apply(C.WAKE_MODE_LOCAL)
            val uris = listOf(player.currentMediaItemIndex, player.nextMediaItemIndex)
                .filter { it in 0 until player.mediaItemCount }
                .mapNotNull { player.getMediaItemAt(it).localConfiguration?.uri }
            val songIds = uris.mapNotNull { AppUris.parseSongId(it.toString()) }
            val othersLocal = uris.filter { AppUris.parseSongId(it.toString()) == null }.all { it.scheme in LOCAL_SCHEMES }
            if (!othersLocal) return apply(C.WAKE_MODE_NETWORK)
            if (songIds.isEmpty()) return apply(C.WAKE_MODE_LOCAL)
            check = scope.launch {
                val local = withContext(Dispatchers.IO) { songIds.all { playsLocally(it) } }
                apply(if (local) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            }
        }

        private fun apply(mode: Int) {
            if (mode != currentMode) {
                currentMode = mode
                player.setWakeMode(mode)
            }
        }

        private companion object {
            val LOCAL_SCHEMES = setOf("file", "content")
        }
    }

    /**
     * Books and episodes as speech: on short focus loss (navigation announcement) ExoPlayer then pauses instead of just getting
     * quieter; with speech, content would otherwise be lost. Music still only gets quieter.
     */
    private class ContentTypeListener(private val player: ExoPlayer) : Player.Listener {
        private var currentType = C.AUDIO_CONTENT_TYPE_MUSIC

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val type = if (mediaItem?.isSpoken == true) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MUSIC
            if (type != currentType) {
                currentType = type
                player.setAudioAttributes(audioAttributes(type), /* handleAudioFocus = */ true)
            }
        }
    }

    /**
     * Saves the music position; while casting only song and position (looked up in the saved queue), because the
     * cast player only holds a window of the queue and knows no shuffle. Only call when music is in the player.
     */
    private fun saveMusicPosition(player: Player) {
        if (player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
            val songId = player.currentMediaItem?.songId ?: return
            queuePersistence.saveRemotePosition(songId, player.currentPosition, applicationScope)
        } else {
            queuePersistence.savePosition(player, applicationScope)
        }
    }

    /** Keeps queue, position and observers (widget) up to date. */
    private inner class PersistenceListener(private val player: Player) : Player.Listener {

        // Audiobooks keep their progress in the database (BookPlaybackListener); the saved music queue
        // must neither be cleared nor reset to its position by them. Nor by the briefly empty
        // queue when switching to the cast device.
        private val holdsSpoken: Boolean get() = player.currentMediaItem?.isSpoken == true || player.awaitsRemoteQueue

        // While casting, the player only holds a window of the queue and knows no shuffle (Media3 `RemoteCastPlayer`);
        // the whole queue is saved by [SessionQueues], the phone's modes stay saved.
        private val isRemote: Boolean get() = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE

        private val saveTrigger = QueueSaveTrigger()

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (holdsSpoken || isRemote) return
            if (!saveTrigger.shouldSave(timeline, reason, player.shuffleModeEnabled)) return
            queuePersistence.saveQueueDebounced(player, applicationScope)
        }

        /**
         * While casting: song and position replaced by a new queue ([onPositionDiscontinuity]). The receiver first reports
         * an empty queue and then the new one; what it was only shows with the following title change.
         */
        private var replacedRemoteSong: Pair<Long, Long>? = null

        /**
         * The last reported playback state was `STATE_ENDED`. When a book replaces music that played to the end, the player has
         * already left that state in [onPositionDiscontinuity], and the old position is the song's end.
         */
        private var ended = false

        override fun onPlaybackStateChanged(playbackState: Int) {
            ended = playbackState == Player.STATE_ENDED
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Books and episodes play without shuffle and repeat, however they were started (app, Android Auto, Assistant);
            // only now, so the music's modes were saved before ([onPositionDiscontinuity]).
            if (mediaItem?.isSpoken == true && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                if (player.shuffleModeEnabled) player.shuffleModeEnabled = false
                if (player.repeatMode != Player.REPEAT_MODE_OFF) player.repeatMode = Player.REPEAT_MODE_OFF
            }
            if (mediaItem != null) {
                queuePersistence.saveLastBook(mediaItem.bookId, applicationScope)
                replacedRemoteSong?.let { (songId, position) ->
                    if (mediaItem.isSpoken) queuePersistence.saveRemotePosition(songId, position, applicationScope)
                }
                replacedRemoteSong = null
            }
            if (!holdsSpoken) saveMusicPosition(player)
        }

        /**
         * A book or episode replaces playing music (`setMediaItems`): afterwards the player already holds the spoken content, and only
         * [oldPosition] knows the song's position. Without this, "Resume music" started the song from the beginning or at the
         * last saved position. Shuffle and repeat are still the music's here (`playBook` sets them afterwards).
         *
         * A seek while paused is saved at once: without playing, nothing else would save it before the app is closed.
         */
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && !player.playWhenReady && !holdsSpoken) saveMusicPosition(player)
            if (reason != Player.DISCONTINUITY_REASON_REMOVE) return
            val songId = oldPosition.mediaItem?.songId ?: return
            if (isRemote) {
                // While casting, the new entry is still empty here (observed on the Chromecast); saving happens on the title change.
                replacedRemoteSong = songId to oldPosition.positionMs
            } else if (newPosition.mediaItem?.isSpoken == true) {
                // Played to the end: like [QueuePersistence.savePosition], otherwise "Resume music" would end again immediately.
                queuePersistence.saveMusicPosition(
                    oldPosition.mediaItemIndex,
                    if (ended) 0L else oldPosition.positionMs,
                    player.shuffleModeEnabled,
                    player.repeatMode,
                    applicationScope,
                )
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying && !holdsSpoken) saveMusicPosition(player)
        }

        // While casting, the player reports "shuffle off" on connect (it knows none); that's not the music's mode.
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (!holdsSpoken && !isRemote) queuePersistence.savePosition(player, applicationScope)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (!holdsSpoken && !isRemote) queuePersistence.savePosition(player, applicationScope)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            // Until the receiver reports the queue, the widget and co. keep showing the last title. If instead
            // nothing comes back to the phone (another app took over the receiver), the device switch reports the state.
            if (player.awaitsRemoteQueue) return
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    // For [NowPlaying.isLoading]: loading can also end without playing (error, paused meanwhile).
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    // For [NowPlaying.waitsForOutput].
                    Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_DEVICE_INFO_CHANGED,
                )
            ) {
                notifyObservers(nowPlayingOf(player))
            }
        }
    }

    private fun nowPlayingOf(player: Player): NowPlaying? {
        val item = player.currentMediaItem ?: return null
        val songId = item.songId
        val bookId = item.bookId
        if (songId == null && bookId == null) return null
        return NowPlaying(
            songId = songId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            albumId = if (bookId == null) item.mediaMetadata.albumIdExtra else null,
            isPlaying = player.isPlaying,
            bookId = bookId,
            isEpisode = bookId != null && item.isEpisode,
            chapter = chapterTitle.takeIf { bookId != null },
            isLoading = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            waitsForOutput = player.playWhenReady &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
        )
    }
}

private const val SHAKE_VIBRATION_MS = 40L
private const val MINUTES_PER_HOUR = 60

/** Request code of [PlaybackService.appLaunch]; the session activity uses 0. */
private const val APP_LAUNCH_REQUEST = 1

/** Request code of [PlaybackService.appLaunch] with [EXTRA_REQUEST_HOME_NETWORK] (review5 P11). */
private const val APP_LAUNCH_HOME_NETWORK_REQUEST = 2

/** How long a mix from the session's button waits for server suggestions; together with the database part well under 2 s. */
private const val SESSION_MIX_SERVER_TIMEOUT_MS = 1_200L

/** Reattaching to a cast session after start can take this long (discovery and connecting). */
private const val REJOIN_WAIT_MS = 45_000L

/** How long resuming playback waits for the receiver of a reattached cast session to report its titles (review5 P15). */
private const val RECEIVER_QUEUE_WAIT_MS = 3_000L

/** After a play key, playback has started by then at the latest, or nothing will play. */
private const val PLAY_KEY_TIMEOUT_MS = 10_000L

/**
 * Main thread. While [player] casts to a reattached session, waits up to [queueWaitMs] for the receiver's titles, then calls
 * [settled] and waits for the rest of [totalMs] if the receiver is still empty. Without a cast session it returns at once without
 * [settled]. `true` if it plays on the device (review5 P15).
 */
internal suspend fun awaitRejoin(player: Player, queueWaitMs: Long, totalMs: Long, settled: () -> Unit): Boolean {
    if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return true
    val started = System.nanoTime()
    val local = awaitLocalOrQueued(player, queueWaitMs)
    settled()
    if (local || player.mediaItemCount > 0) return local
    val waitedMs = (System.nanoTime() - started) / 1_000_000
    return awaitLocalOrQueued(player, (totalMs - waitedMs).coerceAtLeast(0))
}

/**
 * Main thread. Before resuming playback: waits for the restore ([restored]), then, if the app has just [rejoined] a cast session, up
 * to [queueWaitMs] for the receiver's titles. The restore may have finished on the phone before the app rejoined; right after
 * connecting the receiver hasn't reported its titles yet, and resuming replaced them with the saved queue (seen on the device,
 * 2026-11-28; review5 P15). An empty receiver of a session the user started stays empty: no wait there (review5 C4).
 */
internal suspend fun awaitResumable(player: Player, queueWaitMs: Long, rejoined: () -> Boolean, restored: suspend () -> Unit) {
    restored()
    if (rejoined()) awaitLocalOrQueued(player, queueWaitMs)
}

/**
 * Main thread. Waits at most [timeoutMs] until [player] plays on the device again, or, cast, the receiver of a reattached session
 * reports its titles: then there is nothing left to wait for (review5 P15). `true` if it plays on the device.
 */
internal suspend fun awaitLocalOrQueued(player: Player, timeoutMs: Long): Boolean {
    fun settled() = player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || player.mediaItemCount > 0
    withTimeoutOrNull(timeoutMs) {
        callbackFlow {
            val listener = object : Player.Listener {
                override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                    trySend(settled())
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    trySend(settled())
                }
            }
            player.addListener(listener)
            send(settled())
            awaitClose { player.removeListener(listener) }
        }.first { it }
    }
    return player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE
}

/** Main thread. Whether the current item of [player] passes [test] (e.g. a book or episode), on every change. */
private fun currentItemMatches(player: Player, test: (MediaItem) -> Boolean): Flow<Boolean> = callbackFlow {
    fun matches() = player.currentMediaItem?.let(test) == true
    val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            trySend(matches())
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            trySend(matches())
        }
    }
    player.addListener(listener)
    send(matches())
    awaitClose { player.removeListener(listener) }
}.distinctUntilChanged()

/** Folders in the browse tree whose content depends on the last playback. */
private val CONTENT_FOLDERS = listOf(
    MediaIds.HOME,
    MediaIds.RECENT,
    MediaIds.EPISODES_CONTINUE,
    MediaIds.BOOKS_CONTINUE,
)

private fun audioAttributes(contentType: @C.AudioContentType Int): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(contentType)
        .build()
