package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.content.Intent
import android.annotation.SuppressLint
import android.content.res.Resources
import android.os.Bundle
import android.util.Log
import android.os.Build
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.spoken.BookPlaybackSource
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.guava.future

/** Custom action "Toggle favorite" (heart in Android Auto, notification, watch). */
internal const val ACTION_TOGGLE_FAVORITE = "de.kleinabersmart.earloft.TOGGLE_FAVORITE"

/** Chapter back or forward as a button in the notification and Auto (`books_improvements.md` M4). */
internal const val ACTION_CHAPTER_PREVIOUS = "de.kleinabersmart.earloft.CHAPTER_PREVIOUS"
internal const val ACTION_CHAPTER_NEXT = "de.kleinabersmart.earloft.CHAPTER_NEXT"

/**
 * Switch next to a music source in "Music sources" (a custom browse action in Android Auto, [sourceCommandButtons]): turns it on or
 * off. The media ID of the source comes in [MediaConstants.EXTRA_KEY_MEDIA_ID].
 */
internal const val ACTION_SOURCE_ON = "de.kleinabersmart.earloft.SOURCE_ON"
internal const val ACTION_SOURCE_OFF = "de.kleinabersmart.earloft.SOURCE_OFF"

/** Music folders whose content depends on which sources are switched on. */
private val SOURCE_FOLDERS = listOf(
    MediaIds.ALBUMS, MediaIds.ARTISTS, MediaIds.GENRES, MediaIds.PLAYLISTS, MediaIds.FAVORITES, MediaIds.RECENT, MediaIds.HOME, MediaIds.DOWNLOADED,
)

/** Result keys of a custom browse action, read by Android Auto (`androidx.media.utils.MediaConstants`, not in Media3). */
private const val BROWSER_ACTION_RESULT_REFRESH_ITEM = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_RESULT_REFRESH_ITEM"
private const val BROWSER_ACTION_RESULT_MESSAGE = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_RESULT_MESSAGE"

/**
 * The switches of [ACTION_SOURCE_ON] and [ACTION_SOURCE_OFF] for the session ([MediaLibrarySession.Builder.setCommandButtonsForMediaItems]).
 * The symbol shows the current state like a switch: "turn off" sits next to a source that is on.
 */
@OptIn(UnstableApi::class)
internal fun sourceCommandButtons(context: Context): List<CommandButton> = listOf(
    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setDisplayName(context.getString(R.string.source_turn_on))
        .setIconUri(drawableUri(context, R.drawable.ic_browse_source_off))
        .setSessionCommand(SessionCommand(ACTION_SOURCE_ON, Bundle.EMPTY))
        .build(),
    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setDisplayName(context.getString(R.string.source_turn_off))
        .setIconUri(drawableUri(context, R.drawable.ic_browse_source_on))
        .setSessionCommand(SessionCommand(ACTION_SOURCE_OFF, Bundle.EMPTY))
        .build(),
)

/**
 * "Start mix" from the current song as a button next to the heart (Android Auto, system media controls; [SessionMix]) and from the
 * watch's player. Answered once the mix is in place: `ERROR_INVALID_STATE` without a song, otherwise success with the outcome in
 * the extras ([mixStartBundle]), so Android Auto keeps seeing a success as before and learns of an empty mix through `sendError`.
 */
internal const val ACTION_START_MIX = "de.kleinabersmart.earloft.START_MIX"
private const val EXTRA_MIX_OUTCOME = "mixOutcome"
private const val EXTRA_MIX_COUNT = "mixCount"

internal fun mixStartBundle(start: MixStart): Bundle = Bundle().apply {
    putString(
        EXTRA_MIX_OUTCOME,
        when (start) {
            is MixStart.Queued -> "queued"
            MixStart.Empty -> "empty"
            MixStart.Failed -> "failed"
            MixStart.NotStarted -> "notStarted"
        },
    )
    if (start is MixStart.Queued) putInt(EXTRA_MIX_COUNT, start.count)
}

/** The app's reading of the session's answer to [ACTION_START_MIX]. */
internal fun mixStartOf(resultCode: Int, extras: Bundle): MixStart {
    // No song playing is the one answer that needs no message; any other error (a session gone meanwhile) did not start the mix.
    if (resultCode == SessionError.ERROR_INVALID_STATE) return MixStart.NotStarted
    if (resultCode != SessionResult.RESULT_SUCCESS) return MixStart.Failed
    return when (extras.getString(EXTRA_MIX_OUTCOME)) {
        "queued" -> MixStart.Queued(extras.getInt(EXTRA_MIX_COUNT))
        "empty" -> MixStart.Empty
        "failed" -> MixStart.Failed
        else -> MixStart.NotStarted
    }
}

/**
 * Voice request [EXTRA_VOICE_QUERY] from the app: the session sets what it finds, prepares it and plays it, all in one command.
 * It answers with an error and leaves the queue alone if nothing is found or the target can't be started (a book that is not
 * downloaded while offline, an expired login). The app used to send `setMediaItem`, `prepare` and `play` one by one: a rejected
 * `setMediaItem` left the old queue, and the `play` after it continued that (review G10, review5 P5).
 */
internal const val ACTION_PLAY_FROM_SEARCH = "de.kleinabersmart.earloft.PLAY_FROM_SEARCH"

/** Found, but it can't be started right now (not downloaded while offline, an expired login); answered with `ERROR_INVALID_STATE`. */
internal class NotPlayableException(message: String) : UnsupportedOperationException(message)

/** The app's reading of the session's answer to [ACTION_PLAY_FROM_SEARCH]. */
internal fun voicePlayOf(resultCode: Int): VoicePlay = when (resultCode) {
    SessionResult.RESULT_SUCCESS -> VoicePlay.PLAYING
    SessionError.ERROR_INVALID_STATE -> VoicePlay.NOT_PLAYABLE
    else -> VoicePlay.NOTHING_FOUND
}
internal const val EXTRA_VOICE_QUERY = "query"

/**
 * Seek to [EXTRA_TRACK_INDEX] (file of the loaded book) at [EXTRA_POSITION_MS]. The file's index in the player only matches the
 * track index as long as the player holds the whole book; while casting it holds a window, and the session finds the file or loads
 * a window around it (review4 T11).
 */
internal const val ACTION_SEEK_BOOK_TRACK = "de.kleinabersmart.earloft.SEEK_BOOK_TRACK"
internal const val EXTRA_TRACK_INDEX = "trackIndex"
internal const val EXTRA_POSITION_MS = "positionMs"

/**
 * With shuffle: the title at [EXTRA_QUEUE_INDEX] takes the place of the one at [EXTRA_TARGET_INDEX] in the playback order; the list
 * order stays (dragging in the queue shown in playback order). A controller can't set a shuffle order, so the session does it. Answered
 * with `ERROR_INVALID_STATE` without shuffle, while casting or for indices the queue doesn't have.
 */
internal const val ACTION_MOVE_IN_PLAY_ORDER = "de.kleinabersmart.earloft.MOVE_IN_PLAY_ORDER"
internal const val EXTRA_QUEUE_INDEX = "queueIndex"
internal const val EXTRA_TARGET_INDEX = "targetIndex"

/**
 * Browse tree and resolution of media items for all controllers (app, system, watch, Android Auto).
 *
 * The tree's content comes from [BrowseTree] (tabs depending on the enabled areas, at most four). Songs in lists
 * carry their folder in the media ID ([MediaIds.inContext]); if one of them is set alone (tap in Auto),
 * [onSetMediaItems] loads the whole list as the queue. The session prepares a book or episode (`spoken:<id>`)
 * itself, like the app ([startSpoken]).
 *
 * Controllers send items without a playable URI across process boundaries; [onAddMediaItems] and
 * [onSetMediaItems] therefore rebuild them from the database by media ID. Songs that the
 * current player can't play ([SessionPlayerFactory.playableSongIds], e.g. while casting)
 * are dropped.
 */
@OptIn(UnstableApi::class)
internal class LibrarySessionCallback(
    private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val favoritesRepository: FavoritesRepository,
    private val queuePersistence: QueuePersistence,
    private val bookPlaybackSource: BookPlaybackSource,
    private val browseTree: BrowseTree,
    private val continueListening: ContinueListening,
    private val playerFactory: SessionPlayerFactory?,
    private val scope: CoroutineScope,
    /** Headphone and media buttons for books and episodes; `null`: everything as in Media3. */
    private val mediaButtons: SpokenMediaButtons? = null,
    /** Chapter buttons ([ACTION_CHAPTER_NEXT] = `true`); on the main thread. */
    private val onChapterButton: (forward: Boolean) -> Unit = {},
    /** [ACTION_START_MIX]; on the main thread, `null` if no song is playing, otherwise the outcome once the mix is in place. */
    private val onStartMix: () -> Deferred<MixStart>? = { null },
    /** Android Auto asked for the tabs ([PhoneActionPresenter.onRootBrowsed]); on the main thread. */
    private val onRootBrowsed: () -> Unit = {},
    /** A book or episode could not be prepared ([PhoneActionPresenter.onSpokenNotPlayable]); on the main thread. */
    private val onSpokenNotPlayable: (bookId: Long) -> Unit = {},
    /** Android Auto or Automotive disconnected ([PhoneActionPresenter.onCarDisconnected]); on the main thread. */
    private val onCarDisconnected: () -> Unit = {},
    /** Android Auto or Automotive connected ([AutoSleepStart.onCarConnected]); on the main thread. */
    private val onCarConnected: () -> Unit = {},
    /** [ACTION_SEEK_BOOK_TRACK]; on the main thread, `false` if there is no such file. */
    private val onSeekBookTrack: (trackIndex: Int, positionMs: Long) -> Boolean = { _, _ -> false },
    /** [ACTION_MOVE_IN_PLAY_ORDER]; on the main thread, `false` if the order can't be changed (no shuffle, casting, unknown index). */
    private val onMoveInPlayOrder: (index: Int, target: Int) -> Boolean = { _, _ -> false },
    /** Added titles didn't all fit into the music queue ([MAX_MUSIC_QUEUE]); on the main thread. */
    private val onQueueLimited: (QueueLimitNotice) -> Unit = {},
    /** The session's player: told about a refused [onSetMediaItems], so the `prepare` and `play` sent with it don't resume the old queue. */
    private val refusedStarts: RefusedStartPlayer? = null,
    /** Smart shuffle for long lists and the cast receiver's order ([SessionQueues]); `null`: plain random. */
    private val smartShuffler: SmartShuffler? = null,
    /** A trusted controller other than the app itself connected (the car's media system, Android Auto, the system UI). */
    private val onMediaConnected: () -> Unit = {},
    /**
     * Before playback resumes ([onPlaybackResumption] for playback), after the restore: the car pulls the state of the other
     * devices here (concept 18.5).
     */
    private val beforeResumption: suspend () -> Unit = {},
    /** Waits until the service has restored the last queue ([PlaybackService.restoreQueue]). */
    private val awaitRestore: suspend () -> Unit = {},
) : MediaLibrarySession.Callback {

    /** Every new queue goes through [SessionQueues.windowed]; while casting it saves a music queue right away. */
    private val queues = SessionQueues(queuePersistence, playerFactory, scope, smartShuffler)

    /**
     * Must complete immediately: for old `MediaBrowser`s (Android Auto, system) Media3 answers `onGetRoot` on the
     * main thread and waits there for this future without a timeout. A `scope.future` on the main dispatcher would never run
     * (app hangs, ANR).
     */
    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
        LibraryResult.ofItem(
            folderMediaItem(MediaIds.ROOT, context.getString(R.string.app_library), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            LibraryParams.Builder().setExtras(rootExtras()).build(),
        ),
    )

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        // Android Auto remembers lists: folders of an area disabled in the meantime no longer exist.
        if (browseTree.isHidden(parentId)) return@future LibraryResult.ofError(areaDisabled())
        val children = browseTree.children(parentId, firstPage = page == 0, browseActions = browser.maxCommandsForMediaItems > 0)
            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        if (parentId == MediaIds.ROOT) onRootBrowsed()
        val paged = children.drop(page * pageSize).take(pageSize)
        LibraryResult.ofItemList(paged, params)
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
        if (session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) onCarDisconnected()
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        session.notifySearchResultChanged(browser, query, searchResults(query, fresh = true).size, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val items = searchResults(query, fresh = false)
        LibraryResult.ofItemList(items.drop(page * pageSize).take(pageSize), params)
    }

    /** Keyed by the term along with the enabled areas. Runs on the main thread (scope), so it needs no lock. */
    private val lastSearch = LastSearch<Pair<String, List<SpokenMode>>, List<MediaItem>>()

    private suspend fun searchResults(query: String, fresh: Boolean): List<MediaItem> {
        val key = query to browseTree.areas()
        return if (fresh) lastSearch.fresh(key) { browseTree.search(query) } else lastSearch.page(key) { browseTree.search(query) }
    }

    /**
     * Accepts every subscription to a folder that doesn't belong to a disabled area. The default checks via
     * [onGetItem], which only knows songs and books, and thus rejected all folders; Android Auto (compat browser) then never
     * learned of [MediaLibrarySession.notifyChildrenChanged] (areas toggled).
     */
    override fun onSubscribe(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        if (browseTree.isHidden(parentId)) return@future LibraryResult.ofError(areaDisabled())
        // Like the default: Media3 browsers then fetch the content, old ones get it directly anyway.
        if (browser.controllerVersion != MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION) {
            session.notifyChildrenChanged(browser, parentId, Int.MAX_VALUE, params)
        }
        LibraryResult.ofVoid()
    }

    /** For books and episodes, double click and "next" jump to the next chapter ([SpokenMediaButtons]). */
    override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
        val event = keyEventOf(intent) ?: return false
        val external = controllerInfo.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
        return mediaButtons?.onMediaButton(event, external) ?: false
    }

    /** Like Media3 (`DefaultActionFactory.getKeyEvent`): broken extras are not a key. */
    private fun keyEventOf(intent: Intent): KeyEvent? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    } catch (_: RuntimeException) {
        null
    }

    private fun areaDisabled() = SessionError(SessionError.ERROR_NOT_SUPPORTED, context.getString(R.string.area_disabled))

    /**
     * The service is exported for the system, watch and Android Auto, which makes it reachable for every app. Trusted
     * controllers ([isTrustedController]) get everything; foreign apps may control playback, but may neither browse the
     * library nor replace the queue nor set favorites (those would go to the server via the sync queue).
     */
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val trusted = session.isTrustedController(controller, context.packageName)
        Log.d(
            TAG,
            "Controller ${controller.packageName}: ${if (trusted) "trusted" else "playback control only"}, " +
                "${controller.maxCommandsForMediaItems} commands per item",
        )
        if (trusted) grantCoverAccess(controller.packageName)
        if (trusted && controller.packageName != context.packageName) onMediaConnected()
        if (session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) onCarConnected()
        val commands = controllerCommands(trusted)
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(commands.session)
            .setAvailablePlayerCommands(commands.player)
            .build()
    }

    /**
     * The system UI reads the metadata of the platform session directly and loads the cover itself; it only connects
     * ([onConnect]) with the first command (pause, next). That's why it gets the grant right when the service starts.
     * Android discards grants with every app update and every device reboot.
     */
    fun grantSystemUiCoverAccess() {
        systemUiPackage()?.let(::grantCoverAccess)
    }

    /**
     * Package of the system UI from the device configuration (`config_systemUi`, only reachable by name), otherwise the
     * AOSP name. Don't check via the PackageManager: package visibility since API 30 hides it; a wrong name only
     * makes the grant fail ([grantCoverAccess]).
     */
    @SuppressLint("DiscouragedApi")
    private fun systemUiPackage(): String? {
        val system = Resources.getSystem()
        val id = system.getIdentifier("config_systemUi", "string", "android")
        return (if (id != 0) system.getString(id) else null)?.takeIf { it.isNotBlank() } ?: DEFAULT_SYSTEM_UI_PACKAGE
    }

    /**
     * The [CoverProvider] is not exported: trusted controllers get read access to all covers (one
     * prefix grant), so that Android Auto or the system UI can load the `content://` covers of the lists.
     */
    private fun grantCoverAccess(packageName: String) {
        if (packageName == context.packageName || packageName == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME) return
        try {
            context.grantUriPermission(
                packageName,
                CoverProvider.rootUri(context),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cover not granted to $packageName", e)
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> = scope.future {
        when (customCommand.customAction) {
            ACTION_TOGGLE_FAVORITE -> session.player.currentMediaItem?.songId?.let { favoritesRepository.toggleFavorite(it) }
            ACTION_CHAPTER_PREVIOUS -> onChapterButton(false)
            ACTION_CHAPTER_NEXT -> onChapterButton(true)
            ACTION_SOURCE_ON, ACTION_SOURCE_OFF -> {
                val sourceId = args.getString(MediaConstants.EXTRA_KEY_MEDIA_ID)?.let { MediaIds.sourceId(it) }
                    ?: return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                val result = setSource(session, sourceId, enabled = customCommand.customAction == ACTION_SOURCE_ON)
                    ?: return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                return@future SessionResult(SessionResult.RESULT_SUCCESS, result)
            }
            ACTION_START_MIX -> {
                val start = onStartMix() ?: return@future SessionResult(SessionError.ERROR_INVALID_STATE)
                return@future SessionResult(SessionResult.RESULT_SUCCESS, mixStartBundle(start.await()))
            }
            ACTION_SEEK_BOOK_TRACK -> {
                val trackIndex = args.getInt(EXTRA_TRACK_INDEX, -1)
                if (trackIndex < 0 || !onSeekBookTrack(trackIndex, args.getLong(EXTRA_POSITION_MS))) {
                    return@future SessionResult(SessionError.ERROR_BAD_VALUE)
                }
            }
            ACTION_MOVE_IN_PLAY_ORDER -> {
                val moved = onMoveInPlayOrder(args.getInt(EXTRA_QUEUE_INDEX, -1), args.getInt(EXTRA_TARGET_INDEX, -1))
                if (!moved) return@future SessionResult(SessionError.ERROR_INVALID_STATE)
            }
            ACTION_PLAY_FROM_SEARCH -> {
                val player = session.player
                val start = try {
                    voiceItems(player, args.getString(EXTRA_VOICE_QUERY).orEmpty(), C.TIME_UNSET, shuffleOf(player))
                } catch (e: UnsupportedOperationException) {
                    Log.i(TAG, "Voice request from the app not started: ${e.message}")
                    // Found but not startable (offline, login expired) says so instead of "nothing found" (review5 8.12).
                    val error = if (e is NotPlayableException) SessionError.ERROR_INVALID_STATE else SessionError.ERROR_BAD_VALUE
                    return@future SessionResult(error)
                }
                // Like Media3 does after `onSetMediaItems`.
                if (start.startIndex == C.INDEX_UNSET) {
                    player.setMediaItems(start.mediaItems, true)
                } else {
                    player.setMediaItems(start.mediaItems, start.startIndex, start.startPositionMs)
                }
                player.prepare()
                player.playWhenReady = true
            }
            else -> return@future SessionResult(SessionError.ERROR_NOT_SUPPORTED)
        }
        SessionResult(SessionResult.RESULT_SUCCESS)
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
        if (browseTree.isHidden(mediaId)) return@future LibraryResult.ofError(areaDisabled())
        val songId = MediaIds.songId(mediaId)
        val spokenId = MediaIds.spokenId(mediaId)
        val item = when {
            songId != null -> libraryRepository.songs(listOf(songId)).firstOrNull()?.toMediaItem()
            spokenId != null -> browseTree.spokenItem(spokenId)
            // Android Auto reloads the entry after its switch (BROWSER_ACTION_RESULT_REFRESH_ITEM).
            MediaIds.sourceId(mediaId) != null -> browseTree.sourceItem(MediaIds.sourceId(mediaId)!!)
            else -> null
        }
        if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future {
        val player = mediaSession.player
        // At most MAX_MUSIC_QUEUE titles from the current one on; played ones before it make room by themselves (SessionQueues).
        val fitting = when {
            player.currentMediaItem?.isSpoken == true -> mediaItems.size
            // While casting nothing played leaves, and the player only holds the receiver's window (review7 O5).
            player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE -> roomForAdded(castUpcoming(player), mediaItems.size)
            else -> roomForAdded(player.upcomingMusic(), mediaItems.size)
        }
        if (fitting < mediaItems.size) onQueueLimited(QueueLimitNotice(added = fitting, requested = mediaItems.size))
        val items = resolve(player, mediaItems.take(fitting)).map { it.second }
        val factory = playerFactory ?: return@future items
        if (factory.hasPendingItems()) {
            // There's more behind what the player holds: new titles go to its end.
            factory.appendPending(items)
            return@future emptyList()
        }
        // Whatever no longer fits into the player (cast: at most 50 titles in total), the factory hands over later.
        val room = factory.roomIn(player)
        if (items.size <= room) return@future items
        factory.appendPending(items.drop(room))
        items.take(room)
    }

    /**
     * Like [onAddMediaItems]; if the start title is dropped, playback begins at the next remaining one.
     * If the list is longer than the player allows, a window containing the start title is used ([queueWindow]);
     * the factory hands over the rest later ([SessionPlayerFactory.onQueueReplaced]).
     */
    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        refusedStarts?.finished(controller)
        try {
            itemsToSet(mediaSession.player, mediaItems, startIndex, startPositionMs)
        } catch (e: Exception) {
            // Nothing was set: the old queue stays, and the `play` of the same batch must not continue it.
            if (e !is CancellationException) refusedStarts?.refused(controller)
            throw e
        }
    }

    override fun onPlayerInteractionFinished(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, playerCommands: Player.Commands) {
        refusedStarts?.finished(controllerInfo)
    }

    /**
     * The switch next to a music source: turns it on or off and refreshes the list. The result asks Android Auto to reload the entry
     * and to show a message; `null` if the source doesn't exist or music is disabled.
     */
    private suspend fun setSource(session: MediaSession, sourceId: String, enabled: Boolean): Bundle? {
        val source = browseTree.setSource(sourceId, enabled) ?: return null
        (session as? MediaLibrarySession)?.let { library ->
            library.notifyChildrenChanged(MediaIds.SOURCES, browseTree.sourceCount(), null)
            // The songs of the source disappear from or return to all of them.
            for (id in SOURCE_FOLDERS) library.notifyChildrenChanged(id, Int.MAX_VALUE, null)
        }
        val message = context.getString(if (source.enabled) R.string.source_turned_on else R.string.source_turned_off, source.name)
        return Bundle().apply {
            putBoolean(BROWSER_ACTION_RESULT_REFRESH_ITEM, true)
            putString(BROWSER_ACTION_RESULT_MESSAGE, message)
        }
    }

    /** What [onSetMediaItems] sets; throws if nothing can be started. */
    private suspend fun itemsToSet(player: Player, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): MediaItemsWithStartPosition {
        // Taken right away: the app's request for this start must not outlive it when it is refused below.
        val shuffle = shuffleOf(player)
        val single = mediaItems.singleOrNull()
        val voiceQuery = single?.takeIf { it.mediaId.isEmpty() }?.requestMetadata?.searchQuery
        val spokenId = single?.let { MediaIds.spokenId(it.mediaId) }
        val folderPlay = single?.let { MediaIds.folderPlayOf(it.mediaId) }
        val (requested, requestedStart) = when {
            spokenId != null -> return startSpoken(player, spokenId)
            voiceQuery != null -> return voiceItems(player, voiceQuery, startPositionMs, shuffle)
            folderPlay != null -> return folderItems(player, folderPlay)
            // Limited before resolving: a list of the whole library (Auto) would otherwise be looked up title by title.
            else -> expandContext(mediaItems, startIndex).let { (items, start) -> limitedMusic(items, start, shuffle) }
        }
        val resolved = resolve(player, requested)
        if (resolved.isEmpty() && requested.isNotEmpty()) {
            // Nothing playable: keep the queue instead of clearing it.
            throw UnsupportedOperationException("None of the tracks is playable")
        }
        val items = resolved.map { it.second }
        val start = queueStart(resolved.map { it.first }, requestedStart, startPositionMs)
        return windowed(player, items, start.index, start.positionMs, shuffle)
    }

    /**
     * What a voice request [query] sets: the queue and where it starts. Throws [UnsupportedOperationException] if nothing can be
     * started; callers then keep what is playing instead of replacing it with an empty queue (review G10).
     */
    private suspend fun voiceItems(player: Player, query: String, startPositionMs: Long, shuffle: Boolean): MediaItemsWithStartPosition {
        val (requested, requestedStart) = when (val target = voiceTarget(player, query)) {
            is VoiceStart.Ready -> return target.items
            is VoiceStart.Restored -> return target.restored.let {
                windowed(player, it.items, it.startIndex, it.startPositionMs, it.shuffle)
            }
            is VoiceStart.Spoken -> return startSpoken(player, target.bookId)
            // Nothing found (unknown name, podcast without episodes, empty library).
            is VoiceStart.Songs -> target.songs.ifEmpty { throw UnsupportedOperationException("Nothing found for the voice request") }
                .let { songs -> queues.limit(songs, 0, shuffle) { it.id } }
                .let { queue -> queue.items.map { it.toMediaItem() } to queue.startIndex }
        }
        val resolved = resolve(player, requested)
        // Nothing playable: keep the queue instead of clearing it.
        if (resolved.isEmpty()) throw NotPlayableException("None of the tracks is playable")
        val start = queueStart(resolved.map { it.first }, requestedStart, startPositionMs)
        return windowed(player, resolved.map { it.second }, start.index, start.positionMs, shuffle)
    }

    /**
     * "Play" or "Shuffle" from an album's or playlist's folder in Android Auto ([MediaIds.folderPlay]), like the buttons on their pages
     * in the app: "Play" from
     * the first title with shuffle off, "Shuffle" with shuffle on and a start title chosen as there ([SmartShuffler.shuffleStart]).
     * Throws if nothing can be started; the queue and its shuffle then stay.
     */
    private suspend fun folderItems(player: Player, folderPlay: FolderPlay): MediaItemsWithStartPosition {
        // A dynamic playlist in random order plays as last listed, like a tap on its first song.
        val songs = browseTree.songsOf(folderPlay.folderId).orEmpty()
        if (songs.isEmpty()) throw UnsupportedOperationException("${folderPlay.folderId} has no songs")
        val shuffle = folderPlay.shuffle
        val start = if (shuffle) smartShuffler?.shuffleStart(songs) { it.id } ?: songs.indices.random() else 0
        val queue = queues.limit(songs, start, shuffle) { it.id }
        val resolved = resolve(player, queue.items.map { it.toMediaItem() })
        if (resolved.isEmpty()) throw UnsupportedOperationException("None of the tracks is playable")
        // While casting the factory takes the shuffle with the queue ([SessionQueues.windowed]); the cast player would drop it.
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) player.shuffleModeEnabled = shuffle
        val queueStart = queueStart(resolved.map { it.first }, queue.startIndex, 0)
        return windowed(player, resolved.map { it.second }, queueStart.index, queueStart.positionMs, shuffle)
    }

    private fun windowed(player: Player, items: List<MediaItem>, startIndex: Int, startPositionMs: Long, shuffle: Boolean) =
        queues.windowed(player, items, startIndex, startPositionMs, shuffle)

    /**
     * The shuffle a new music queue keeps, as on the phone: while casting the one the app's start asked for or the phone's, since the
     * cast player knows none and reports "off" (a list from the car or a voice request went to the receiver in list order, and the app
     * shuffled its own lists, C3). Once per start ([SessionPlayerFactory.takeStartShuffle]).
     */
    private fun shuffleOf(player: Player): Boolean = playerFactory?.takeStartShuffle(player) ?: player.shuffleModeEnabled

    /**
     * While casting: the titles of the whole queue still to play, the current one included, held-back ones too; the phone gets them
     * back when casting ends. All of them with "repeat all".
     */
    private fun castUpcoming(player: Player): Int {
        val (queue, index) = playerFactory?.remoteQueue() ?: return player.upcomingMusic()
        return if (player.repeatMode == Player.REPEAT_MODE_ALL) queue.size else queue.size - index.coerceIn(0, queue.size)
    }

    /** [items] limited to [MAX_MUSIC_QUEUE] titles ([limitQueue]); a list with a book or episode file stays as it is. */
    private fun limitedMusic(items: List<MediaItem>, startIndex: Int, shuffle: Boolean): Pair<List<MediaItem>, Int> {
        if (items.size <= MAX_MUSIC_QUEUE || items.any { it.isSpoken }) return items to startIndex
        val queue = queues.limit(items, startIndex, shuffle) { it.songId }
        return queue.items to queue.startIndex
    }

    /**
     * A single song from a list (Android Auto only sends the media ID) becomes the whole list with this
     * song as start. Everything else stays unchanged.
     */
    private suspend fun expandContext(mediaItems: List<MediaItem>, startIndex: Int): Pair<List<MediaItem>, Int> {
        val item = mediaItems.singleOrNull() ?: return mediaItems to startIndex
        val folderId = MediaIds.contextOf(item.mediaId) ?: return mediaItems to startIndex
        val songs = browseTree.songsOf(folderId) ?: return mediaItems to startIndex
        val index = startIndexIn(songs.map { it.id }, item.mediaId)
        if (index < 0) return mediaItems to startIndex
        return songs.map { it.toMediaItem() } to index
    }

    /** How the session starts on "Play …". */
    private sealed interface VoiceStart {
        /** What is in the player already (resume); with cast only its window, the rest stays in the factory's reserve. */
        class Ready(val items: MediaItemsWithStartPosition) : VoiceStart

        /** The saved music queue (resume). */
        class Restored(val restored: RestoredQueue) : VoiceStart
        class Spoken(val bookId: Long) : VoiceStart
        class Songs(val songs: List<Song>) : VoiceStart
    }

    /**
     * What plays on "Play …", only from enabled areas. With a term: [BrowseTree.voice]. Without a term it
     * resumes: what is in the player, otherwise the last listened book or episode, otherwise the saved
     * music queue; if there is none of those, [BrowseTree.voiceWithoutQuery].
     */
    private suspend fun voiceTarget(player: Player, query: String): VoiceStart {
        if (query.isNotBlank()) return browseTree.voice(query).toVoiceStart()
        val areas = browseTree.areas()
        if (player.mediaItemCount > 0 && player.currentMediaItem?.area in areas) {
            val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
            return VoiceStart.Ready(MediaItemsWithStartPosition(items, player.currentMediaItemIndex, player.currentPosition))
        }
        queuePersistence.lastBookId()?.takeIf { browseTree.isSpokenEnabled(it, areas) }?.let { return VoiceStart.Spoken(it) }
        if (SpokenMode.MUSIC in areas) {
            queuePersistence.restore()?.let { restored ->
                player.shuffleModeEnabled = restored.shuffle
                player.repeatMode = restored.repeatMode
                return VoiceStart.Restored(restored)
            }
        }
        return browseTree.voiceWithoutQuery().toVoiceStart()
    }

    private fun VoiceTarget.toVoiceStart(): VoiceStart = when (this) {
        is VoiceTarget.Spoken -> VoiceStart.Spoken(bookId)
        is VoiceTarget.Songs -> VoiceStart.Songs(songs)
        else -> VoiceStart.Songs(emptyList())
    }

    /**
     * A book or episode from the browse tree or via voice command: like [PlaybackConnection.playBook] in the app
     * (saved position with rewind, speed, without shuffle/repeat, episode at the front of "Continue listening").
     */
    private suspend fun startSpoken(player: Player, bookId: Long): MediaItemsWithStartPosition {
        if (!browseTree.isSpokenEnabled(bookId)) throw UnsupportedOperationException("Area of book $bookId is turned off")
        continueListening.started(bookId)
        val prepared = withContext(Dispatchers.IO) { bookPlaybackSource.prepare(bookId) }
        if (prepared == null) {
            onSpokenNotPlayable(bookId)
            throw NotPlayableException("Book $bookId not playable")
        }
        // The cast receiver can't load it: the factory has said why, the queue stays.
        if (!playerFactory.canPlay(prepared)) throw NotPlayableException("Book $bookId not castable")
        val start = prepared.timeline.locate(prepared.startPositionMs)
        // Shuffle and repeat go off only once the book is in the player (PlaybackService): here the music is still loaded, and
        // switching them off now would be saved as the music's modes. The window is in book order regardless.
        player.setPlaybackSpeed(prepared.speed)
        return windowed(player, prepared.toMediaItems(), start.trackIndex, start.offsetMs, shuffle = false)
    }

    /** Rebuilt items along with their position in [mediaItems]; unknown and unplayable songs are missing. */
    private suspend fun resolve(player: Player, mediaItems: List<MediaItem>): List<Pair<Int, MediaItem>> {
        val songIds = mediaItems.mapNotNull { it.songId }.distinct()
        val songs = libraryRepository.songs(songIds).associateBy { it.id }
        val playable = playerFactory?.playableSongIds(player, songs.keys) ?: songs.keys
        return mediaItems.mapIndexedNotNull { index, item ->
            // Audiobooks are already fully built (BookMediaItems) and pass through unchanged.
            if (item.isSpoken) return@mapIndexedNotNull index to item
            item.songId?.takeIf { it in playable }?.let(songs::get)?.let { index to it.toMediaItem() }
        }
    }

    /**
     * [isForPlayback] `false`: the system UI only wants metadata for the resumption notification (e.g. after
     * the device reboots); then the current title suffices, and nothing changes in the player.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
        // The system UI loads the cover of the resumption card itself; the grant for it was given at the start of the
        // service ([grantSystemUiCoverAccess]).
        if (isForPlayback) {
            // If "play" (headphones, widget, resumption card) comes right after the service starts, its restore is
            // still running. If the restore won, the book is already in the player and has remembered the pause; a
            // second load via prepare() would then rewind twice (prepare applies the rule, the playback
            // afterwards once more). In that case the loaded state stays.
            awaitRestore()
            beforeResumption()
            val player = mediaSession.player
            if (player.mediaItemCount > 0) {
                val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
                return@future MediaItemsWithStartPosition(items, player.currentMediaItemIndex, player.currentPosition)
            }
        }
        // If a book or episode played last, it is resumed instead of the music queue; not if its
        // area has been disabled in the meantime.
        val areas = browseTree.areas()
        queuePersistence.lastBookId()?.takeIf { browseTree.isSpokenEnabled(it, areas) }?.let { bookId ->
            // Metadata only (system UI): without rewinding and without writing, as at service start.
            val prepared = withContext(Dispatchers.IO) {
                if (isForPlayback) bookPlaybackSource.prepare(bookId) else bookPlaybackSource.restore(bookId)
            }
            if (prepared != null) {
                val start = prepared.timeline.locate(prepared.startPositionMs)
                val items = prepared.toMediaItems()
                if (!isForPlayback) {
                    // As with music: the system UI doesn't know earloft://cover, hence the CoverProvider URI.
                    val current = items[start.trackIndex]
                    val withCover = current.buildUpon()
                        .setMediaMetadata(
                            current.mediaMetadata.buildUpon().setArtworkUri(CoverProvider.bookCoverUri(context, bookId)).build(),
                        )
                        .build()
                    return@future MediaItemsWithStartPosition(listOf(withCover), 0, start.offsetMs)
                }
                // The cast receiver can't load it: the factory has said why, as when starting it ([startSpoken]).
                if (!playerFactory.canPlay(prepared)) {
                    throw NotPlayableException("Book $bookId not castable")
                }
                mediaSession.player.shuffleModeEnabled = false
                mediaSession.player.repeatMode = Player.REPEAT_MODE_OFF
                mediaSession.player.setPlaybackSpeed(prepared.speed)
                return@future windowed(mediaSession.player, items, start.trackIndex, start.offsetMs, shuffle = false)
            }
        }
        if (SpokenMode.MUSIC !in areas) throw UnsupportedOperationException("Music is turned off")
        val restored = queuePersistence.restore() ?: throw UnsupportedOperationException("No saved queue")
        if (!isForPlayback) {
            val current = restored.items.getOrNull(restored.startIndex)
                ?: throw UnsupportedOperationException("No saved queue")
            // The system UI loads the cover itself and doesn't know earloft://cover (see CoverProvider).
            val coverUri = current.mediaMetadata.albumIdExtra?.let { CoverProvider.albumCoverUri(context, it) }
            val withCover = current.buildUpon()
                .setMediaMetadata(current.mediaMetadata.buildUpon().setArtworkUri(coverUri).build())
                .build()
            return@future MediaItemsWithStartPosition(listOf(withCover), 0, restored.startPositionMs)
        }
        mediaSession.player.shuffleModeEnabled = restored.shuffle
        mediaSession.player.repeatMode = restored.repeatMode
        windowed(mediaSession.player, restored.items, restored.startIndex, restored.startPositionMs, restored.shuffle)
    }

    private companion object {
        const val TAG = "LibrarySession"
        const val DEFAULT_SYSTEM_UI_PACKAGE = "com.android.systemui"
    }
}

/**
 * The app itself ([ownPackage]), the system (notification, lock screen, resumption after reboot; also apps with media control
 * permission or acting as notification listener, like the watch companion app) and Android Auto/Automotive.
 *
 * Those after the system are recognised by their package name. A Media3 controller only names it itself; if Media3 could not
 * check it against the caller (the package is not visible to the app), any app could claim to be the app itself or Android Auto.
 * Such a name doesn't count. Older controllers (Android Auto, the system UI) connect through the platform, which knows the
 * caller.
 *
 * Known residual risk, accepted on purpose: below Android 13 the platform does not verify the name of a legacy controller
 * either, so an app that impersonates Android Auto there could replace the queue and set favorites, nothing more (see
 * `ideas/konzept_und_architektur.md`, media session). Trusting only [MediaSession.ControllerInfo.isPackageNameVerified] would
 * close that gap but take both commands away from Android Auto on Android 9-12.
 */
@OptIn(UnstableApi::class)
internal fun MediaSession.isTrustedController(controller: MediaSession.ControllerInfo, ownPackage: String): Boolean {
    if (controller.isTrusted) return true
    val knownName = controller.isPackageNameVerified ||
        controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
    return knownName && (
        controller.packageName == ownPackage ||
            isMediaNotificationController(controller) ||
            isAutoCompanionController(controller) ||
            isAutomotiveController(controller)
        )
}

/** What a controller may do on the session ([LibrarySessionCallback.onConnect]). */
internal class ControllerCommands(val session: SessionCommands, val player: Player.Commands)

/**
 * Trusted controllers get the library, the queue and the app's own commands; foreign apps only play, seek, change title and
 * volume, but neither browse, replace the queue nor set favorites (those would go to the server via the sync queue).
 */
@OptIn(UnstableApi::class)
internal fun controllerCommands(trusted: Boolean): ControllerCommands = if (trusted) {
    ControllerCommands(
        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .add(SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
            .add(SessionCommand(ACTION_CHAPTER_PREVIOUS, Bundle.EMPTY))
            .add(SessionCommand(ACTION_CHAPTER_NEXT, Bundle.EMPTY))
            .add(SessionCommand(ACTION_START_MIX, Bundle.EMPTY))
            .add(SessionCommand(ACTION_PLAY_FROM_SEARCH, Bundle.EMPTY))
            .add(SessionCommand(ACTION_SEEK_BOOK_TRACK, Bundle.EMPTY))
            .add(SessionCommand(ACTION_MOVE_IN_PLAY_ORDER, Bundle.EMPTY))
            .add(SessionCommand(ACTION_SOURCE_ON, Bundle.EMPTY))
            .add(SessionCommand(ACTION_SOURCE_OFF, Bundle.EMPTY))
            .build(),
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
    )
} else {
    ControllerCommands(
        SessionCommands.EMPTY,
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .build(),
    )
}

/**
 * Where in the folder's [songIds] the tapped song [mediaId] starts: at the position the browse tree gave it if the same song is still
 * there (a playlist may hold it twice, review5 P17), otherwise at its first occurrence; `-1` if it isn't in the folder anymore.
 */
internal fun startIndexIn(songIds: List<Long>, mediaId: String): Int {
    val songId = MediaIds.songId(mediaId) ?: return -1
    MediaIds.positionOf(mediaId)?.takeIf { songIds.getOrNull(it) == songId }?.let { return it }
    return songIds.indexOf(songId)
}

/** Start of a replaced queue: index in the kept titles and position in it. */
internal data class QueueStart(val index: Int, val positionMs: Long)

/**
 * Where a replaced queue starts once unknown and unplayable titles are dropped ([LibrarySessionCallback.onSetMediaItems]).
 * [kept] are the positions of the remaining titles in the request. The requested title keeps its position; if it was dropped,
 * the next remaining one starts from the beginning (the first one if none follows). Without a requested start
 * ([C.INDEX_UNSET]) the player decides.
 */
internal fun queueStart(kept: List<Int>, requestedStart: Int, startPositionMs: Long): QueueStart {
    if (requestedStart == C.INDEX_UNSET) return QueueStart(C.INDEX_UNSET, startPositionMs)
    val index = kept.indexOfFirst { it >= requestedStart }
    val position = if (index >= 0 && kept[index] == requestedStart) startPositionMs else 0
    return QueueStart(index.coerceAtLeast(0), position)
}
