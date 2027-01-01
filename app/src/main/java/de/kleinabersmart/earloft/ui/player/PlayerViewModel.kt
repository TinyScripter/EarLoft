package de.kleinabersmart.earloft.ui.player

import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.model.Artist
import de.kleinabersmart.earloft.core.playback.QueueEntry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.data.repository.AlbumColorRepository
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsSettings
import de.kleinabersmart.earloft.core.data.repository.SongLyrics
import de.kleinabersmart.earloft.core.model.Lyrics
import de.kleinabersmart.earloft.core.playback.EndlessMixSettings
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.SavedMusicQueue
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarSettings
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
import de.kleinabersmart.earloft.core.playback.waveform.Waveform
import de.kleinabersmart.earloft.core.playback.waveform.WaveformRepository
import de.kleinabersmart.earloft.core.playback.waveform.WaveformState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.orOnError

/** How the seek bar of the current song looks. */
sealed interface SeekBarLook {
    data object Plain : SeekBarLook

    /** [waveform] is `null` while it is being computed. */
    data class Loudness(val style: SeekBarStyle, val waveform: Waveform?) : SeekBarLook
}

/** Thin wrapper around [PlaybackConnection] so the player UI can get it via Hilt. */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val playbackConnection: PlaybackConnection,
    private val favoritesRepository: FavoritesRepository,
    private val lyricsRepository: LyricsRepository,
    lyricsSettings: LyricsSettings,
    private val albumColorRepository: AlbumColorRepository,
    private val miniPlayerVisibility: MiniPlayerVisibility,
    private val libraryRepository: LibraryRepository,
    private val endlessMixSettings: EndlessMixSettings,
    seekBarSettings: SeekBarSettings,
    private val waveformRepository: WaveformRepository,
) : ViewModel() {

    /** Where "go to artist" leads from [entry]. */
    suspend fun artistsOf(entry: QueueEntry): List<Artist> = artistsOfSong(entry.songId, entry.albumId)

    /** Where "go to artist" leads from a song (player and song menus). */
    suspend fun artistsOfSong(songId: Long, albumId: Long?): List<Artist> = libraryRepository.artistsOfSong(songId, albumId)

    val state: StateFlow<PlayerState> = playbackConnection.state

    /** The song in the player, playing or paused; `null` with a book or episode. */
    val currentSongId: StateFlow<Long?> = state.map { it.markedSongId() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), state.value.markedSongId())

    /** "Keep playing" (the same setting as in Music → Playback), switchable in the music queue. */
    val endlessMix: StateFlow<Boolean> = endlessMixSettings.enabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setEndlessMix(enabled: Boolean) {
        viewModelScope.launch { endlessMixSettings.setEnabled(enabled) }
    }

    /**
     * Length of the songs still to come after the current one, in the player's order (also shuffled), for the queue's title
     * (with the rest of the current song: time left); `null` while unknown and while casting, where the player only holds a
     * window of the queue (review H9).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val queueLaterMs: StateFlow<Long?> = state
        .map { current -> current.laterIndices.mapNotNull { current.queue.getOrNull(it)?.songId }.takeUnless { current.isRemote } }
        .distinctUntilChanged()
        .mapLatest { later ->
            if (later == null) return@mapLatest null
            val durations = libraryRepository.songs(later.distinct()).associate { it.id to it.durationMs }
            later.sumOf { durations[it] ?: 0L }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The user has swiped the mini player away; applies until the next playback. */
    val miniPlayerHidden: StateFlow<Boolean> = miniPlayerVisibility.hidden

    fun hideMiniPlayer() = miniPlayerVisibility.hide(state.value.itemKey, playbackConnection.currentPositionMs)
    fun showMiniPlayer() = miniPlayerVisibility.show()

    /**
     * As soon as something plays again (from a list, the notification, via Bluetooth), the mini player is back; also if it
     * played and paused while no screen was open (Android Auto, the watch): then title or position differ from the hidden ones.
     *
     * Runs only while the UI is started (see `EarLoftApp`): a collector in [viewModelScope] would hold a subscriber of the
     * connection for as long as the activity lives, so the playback service would stay bound in the background (review T9).
     * On every start the current state arrives first, which catches what happened in the meantime. The position only counts once
     * the player is connected: after the release in the background, [state] keeps its last value while the position is 0 until
     * the reconnect, which would look like playing elsewhere (review4 8.6 Y1).
     */
    suspend fun keepMiniPlayerInSync() {
        combine(state, playbackConnection.connected, ::Pair).collect { (current, connected) ->
            when {
                current.isPlaying -> miniPlayerVisibility.show()
                current.hasMedia && connected -> miniPlayerVisibility.showIfMovedOn(current.itemKey, playbackConnection.currentPositionMs)
            }
        }
    }

    /** The saved music queue while a book or episode is loaded (music start). */
    val savedMusicQueue: StateFlow<SavedMusicQueue?> = playbackConnection.savedMusicQueue
        .orOnError(null)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Resumes the music at title [index] of the [savedMusicQueue], replacing the spoken content. */
    fun resumeMusic(index: Int) = playbackConnection.resumeMusic(index)

    /** Primary color of the current title's album for the color scheme; `null` without album or cover. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val seedColor: StateFlow<Int?> = state
        .map { it.current?.albumId }
        .distinctUntilChanged()
        .flatMapLatest { albumId -> albumId?.let(albumColorRepository::seedColor) ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val isCurrentFavorite: StateFlow<Boolean> = state
        .map { it.current?.songId }
        .distinctUntilChanged()
        .flatMapLatest { songId -> songId?.let(favoritesRepository::isFavorite) ?: flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Songs that aren't completely on the device keep the plain slider, whatever the setting. Only computed while the player is open. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val seekBar: StateFlow<SeekBarLook> = combine(seekBarSettings.style, state.map { it.current?.songId }.distinctUntilChanged(), ::Pair)
        .flatMapLatest { (style, songId) ->
            if (style == SeekBarStyle.PLAIN || songId == null) {
                flowOf(SeekBarLook.Plain)
            } else {
                waveformRepository.waveform(songId).map { waveform ->
                    when (waveform) {
                        WaveformState.Loading -> SeekBarLook.Loudness(style, null)
                        is WaveformState.Ready -> SeekBarLook.Loudness(style, waveform.waveform)
                        WaveformState.Unavailable -> SeekBarLook.Plain
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SeekBarLook.Plain)

    private val _lyricsVisible = MutableStateFlow(false)
    val lyricsVisible: StateFlow<Boolean> = _lyricsVisible.asStateFlow()
    private val lyricsRetry = MutableStateFlow(0)

    /** Lyrics of the current title including their origin; `null` while loading. Only loaded once they are shown. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lyrics: StateFlow<SongLyrics?> = combine(_lyricsVisible, state.map { it.current?.songId }.distinctUntilChanged(), lyricsRetry) { visible, songId, _ ->
        songId.takeIf { visible }
    }
        .flatMapLatest { songId ->
            if (songId == null) flowOf<SongLyrics?>(null) else flow<SongLyrics?> {
                emit(null)
                emit(lyricsRepository.songLyrics(songId))
            }.catch { emit(SongLyrics(Lyrics.Unavailable)) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * `false` only while the current song certainly has no lyrics ([LyricsRepository.certainlyNone]: file and servers, LRCLIB only
     * if it already answered), so the player greys out its lyrics button; `true` while unknown, loading or failed. Checked again
     * whenever the stored lyrics change (e.g. LRCLIB switched on or off). While the lyrics are shown, the button stays usable to
     * hide them, and nothing is looked up besides [lyrics].
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lyricsAvailable: StateFlow<Boolean> = combine(_lyricsVisible, state.map { it.current?.songId }.distinctUntilChanged()) { visible, songId ->
        songId.takeUnless { visible }
    }
        .distinctUntilChanged()
        .flatMapLatest { songId ->
            if (songId == null) {
                flowOf(true)
            } else {
                lyricsRepository.storedChanges(songId)
                    .mapLatest {
                        try {
                            !lyricsRepository.certainlyNone(songId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            true
                        }
                    }
                    .onStart { emit(true) }
                    .catch { emit(true) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /**
     * Synced lyrics of the current song for the mini player, if switched on there (Settings → Music → Appearance); `null` without (also
     * while loading). Never asks LRCLIB ([LyricsRepository.songLyrics] without `askOnline`), but uses what the player found there:
     * whenever the song's stored lyrics change, they are read again (the full player has its own instance of this view model, so
     * the store is what they share). The lines carry their song: after a pause the last value may still belong to the previous one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val miniPlayerLyrics: StateFlow<MiniPlayerLyrics?> = combine(
        lyricsSettings.miniPlayerLyrics,
        state.map { it.current?.songId }.distinctUntilChanged(),
    ) { enabled, songId -> songId.takeIf { enabled } }
        .distinctUntilChanged()
        .flatMapLatest { songId ->
            if (songId == null) {
                flowOf(null)
            } else {
                lyricsRepository.storedChanges(songId)
                    .mapLatest {
                        // Per read: one that fails (the song deleted by a sync meanwhile) doesn't end the observation.
                        try {
                            (lyricsRepository.songLyrics(songId, askOnline = false).lyrics as? Lyrics.Synced)
                                ?.let { MiniPlayerLyrics(songId, it.lines) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                    // The observation itself failing (database closed during a restore) only ends the lyrics, not the app.
                    .catch { emit(null) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun toggleLyrics() {
        _lyricsVisible.value = !_lyricsVisible.value
    }

    fun retryLyrics() {
        lyricsRetry.value++
    }

    /** Remaining time of the sleep timer; `null` while none is running. */
    val sleepTimerRemainingMs: StateFlow<Long?> = playbackConnection.sleepTimerRemainingMs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun startSleepTimer(minutes: Int) = playbackConnection.startSleepTimer(minutes)

    /** Whether the running timer stops at the end of the song (for the line below the buttons). */
    val sleepTimerToEnd: StateFlow<Boolean> = playbackConnection.sleepTimerToEnd
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Sleep timer until the end of the current song, like "until the end of the chapter" for books. */
    fun startSleepTimerToEnd() = playbackConnection.startSleepTimerToEnd()
    fun cancelSleepTimer() = playbackConnection.cancelSleepTimer()

    val currentPositionMs: Long get() = playbackConnection.currentPositionMs

    /** Position jumps so the display catches up even while paused. */
    val positionJumps: Flow<Unit> = playbackConnection.positionJumps

    /** See [PlaybackConnection.playbackStarts]. */
    val playbackStarts: Flow<Unit> = playbackConnection.playbackStarts

    fun togglePlayPause() = playbackConnection.togglePlayPause()
    fun next() = playbackConnection.next()
    fun previous() = playbackConnection.previous()
    fun seekTo(positionMs: Long) = playbackConnection.seekTo(positionMs)
    fun toggleShuffle() = playbackConnection.toggleShuffle()
    fun cycleRepeatMode() = playbackConnection.cycleRepeatMode()
    fun skipToQueueItem(index: Int) = playbackConnection.skipToQueueItem(index)
    fun removeQueueItem(index: Int) = playbackConnection.removeQueueItem(index)
    fun moveQueueItem(from: Int, to: Int) = playbackConnection.moveQueueItem(from, to)
    fun moveInPlayOrder(index: Int, target: Int) = playbackConnection.moveInPlayOrder(index, target)
    fun clearQueue() = playbackConnection.clearQueue()

    /** The whole queue for "Save queue as playlist", also while casting ([PlaybackConnection.queueSongIds]). */
    suspend fun queueSongIds(): List<Long> = playbackConnection.queueSongIds()

    fun toggleFavorite() {
        val songId = state.value.current?.songId ?: return
        viewModelScope.launch { favoritesRepository.toggleFavorite(songId) }
    }
}

/** Identifies the loaded title for [MiniPlayerVisibility] and [MiniPlayerScrollHide]. */
internal val PlayerState.itemKey: String?
    get() = spoken?.let { "book:${it.bookId}" } ?: current?.let { "song:${it.songId}" }

/** The song that lists mark as the current one; while a book or episode is loaded, none. */
internal fun PlayerState.markedSongId(): Long? = if (spoken == null) current?.songId else null
