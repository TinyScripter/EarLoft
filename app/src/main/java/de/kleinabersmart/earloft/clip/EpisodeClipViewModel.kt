package de.kleinabersmart.earloft.clip

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.share.EpisodeClipSource
import de.kleinabersmart.earloft.core.data.share.SharePosition
import de.kleinabersmart.earloft.core.data.share.ShareRepository
import de.kleinabersmart.earloft.core.data.share.ShareTarget
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.ui.spoken.formatClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** The clip being made: the episode, the chosen part, whether it is being listened to and how far the export is. */
data class ClipUiState(
    val bookId: Long,
    val source: EpisodeClipSource,
    val range: ClipRange,
    /** The episode may be shared as a link (public feed); otherwise only the audio file goes out. */
    val linkable: Boolean = false,
    val previewing: Boolean = false,
    /** 0…1 while the audio file is being made; `null` otherwise. */
    val exportProgress: Float? = null,
    val failed: Boolean = false,
)

/** What the sheet hands to the system's share sheet. */
sealed interface ClipShare {
    /** The clip as an audio file, with the text and link of the part (if the episode may be linked). */
    data class Audio(val uri: Uri, val subject: String, val text: String?) : ClipShare

    data class Link(val subject: String, val text: String) : ClipShare
}

/**
 * Clips of an episode (concept 13, podcast_improvements 6.4): a part of up to [ClipRange.MAX_MS], listened to with a player of its
 * own (the session's player keeps its place; it pauses) and shared as an audio file ([EpisodeClipper]) or as a link with the time
 * range. Nothing is stored: the file lives in the cache until the next clip.
 */
@HiltViewModel
@OptIn(UnstableApi::class)
class EpisodeClipViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val shares: ShareRepository,
    private val clipper: EpisodeClipper,
    private val connection: PlaybackConnection,
) : ViewModel() {

    private val _state = MutableStateFlow<ClipUiState?>(null)
    val state: StateFlow<ClipUiState?> = _state.asStateFlow()

    private val _shares = Channel<ClipShare>(Channel.BUFFERED)
    val shareRequests: Flow<ClipShare> = _shares.receiveAsFlow()

    /** The episode to clip is gone, e.g. removed from the feed since. */
    private val _gone = Channel<Unit>(Channel.CONFLATED)
    val gone: Flow<Unit> = _gone.receiveAsFlow()

    private var preview: ExoPlayer? = null
    private var export: Job? = null

    /**
     * Opens the clip of [bookId] at [positionMs]; [durationMs] is the player's, if the database doesn't know the length. Again for
     * the same episode (the sheet recreated after turning the device) the chosen part stays.
     */
    fun open(bookId: Long, positionMs: Long, durationMs: Long) {
        if (_state.value?.bookId == bookId) return
        viewModelScope.launch {
            val source = shares.clipSource(bookId)
            if (source == null) {
                _gone.send(Unit)
                return@launch
            }
            val duration = maxOf(source.durationMs, durationMs)
            _state.value = ClipUiState(bookId, source, ClipRange.from(positionMs, duration), source.linkable)
        }
    }

    /** The sheet was closed: the preview and a running export stop, the next clip starts afresh. */
    fun close() {
        cancelExport()
        stopPreview()
        _state.value = null
    }

    fun setStart(ms: Long) = edit { it.withStart(ms) }

    fun setEnd(ms: Long) = edit { it.withEnd(ms) }

    private fun edit(change: (ClipRange) -> ClipRange) {
        stopPreview()
        _state.update { it?.copy(range = change(it.range), failed = false) }
    }

    /** Plays the chosen part once, or stops it. */
    fun togglePreview() {
        val current = _state.value ?: return
        if (current.previewing) {
            stopPreview()
            return
        }
        connection.pause()
        val player = preview ?: ExoPlayer.Builder(context)
            .setMediaSourceFactory(clipper.mediaSourceFactory)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) stopPreview()
                    }

                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        Log.w(TAG, "Clip preview failed", error)
                        stopPreview()
                        _state.update { it?.copy(failed = true) }
                    }
                })
                preview = player
            }
        player.setMediaItem(clipItem(current))
        player.prepare()
        player.play()
        _state.update { it?.copy(previewing = true) }
    }

    private fun stopPreview() {
        preview?.let {
            it.stop()
            it.clearMediaItems()
        }
        _state.update { it?.copy(previewing = false) }
    }

    /** Makes the audio file and then asks for the share sheet; a second call while it runs does nothing. */
    fun shareAudio() {
        val current = _state.value ?: return
        if (export?.isActive == true) return
        stopPreview()
        export = viewModelScope.launch {
            _state.update { it?.copy(exportProgress = 0f, failed = false) }
            val directory = File(context.cacheDir, CLIP_DIR).apply {
                deleteRecursively()
                mkdirs()
            }
            val file = File(directory, "${fileName(current)}.m4a")
            try {
                clipper.cut(current.source.uri, current.range, file) { progress -> _state.update { it?.copy(exportProgress = progress) } }
                val text = shareText(current)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.shared", file)
                _shares.send(ClipShare.Audio(uri, text?.first ?: current.source.title, text?.second))
                _state.update { it?.copy(exportProgress = null) }
            } catch (e: CancellationException) {
                _state.update { it?.copy(exportProgress = null) }
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Clip of episode ${current.bookId} not made", e)
                _state.update { it?.copy(exportProgress = null, failed = true) }
            }
        }
    }

    fun cancelExport() {
        export?.cancel()
        export = null
    }

    /** Shares title and link with the time range; only offered if the episode may be linked ([ShareRepository]). */
    fun shareLink() {
        val current = _state.value ?: return
        viewModelScope.launch {
            shareText(current)?.let { (subject, text) -> _shares.send(ClipShare.Link(subject, text)) }
        }
    }

    /** Subject and text for sharing the part; `null` if the episode can't be shared as a link (private feed, from the device). */
    private suspend fun shareText(state: ClipUiState): Pair<String, String>? {
        val label = context.getString(R.string.clip_share_label, formatClock(state.range.startMs), formatClock(state.range.endMs))
        val position = SharePosition(state.range.startMs, label, state.range.endMs)
        return shares.content(ShareTarget.Book(state.bookId, position))?.let { it.subject to it.text }
    }

    private fun clipItem(state: ClipUiState): MediaItem = MediaItem.Builder()
        .setUri(state.source.uri.toUri())
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(state.range.startMs).setEndPositionMs(state.range.endMs).build(),
        )
        .build()

    /** "Episode title 12.03–12.33": readable for the recipient, without characters file systems refuse. */
    private fun fileName(state: ClipUiState): String {
        val times = "${formatClock(state.range.startMs)}–${formatClock(state.range.endMs)}".replace(':', '.')
        val title = state.source.title.replace(UNSAFE_FILE_NAME_CHARS, " ").replace(SPACES, " ").trim().take(MAX_TITLE_IN_NAME).trim()
        return listOf(title, times).filter { it.isNotBlank() }.joinToString(" ")
    }

    override fun onCleared() {
        preview?.release()
        preview = null
    }

    private companion object {
        const val TAG = "EpisodeClip"
        const val CLIP_DIR = "shared/clip"
        const val MAX_TITLE_IN_NAME = 60
        val UNSAFE_FILE_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

        /** "Magdeburg: Ermittlungen" would otherwise become "Magdeburg  Ermittlungen". */
        val SPACES = Regex("\\s+")
    }
}
