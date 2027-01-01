package de.kleinabersmart.earloft.wear

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.google.android.gms.wearable.MessageClient
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.podcast.ContinueListening
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.spoken.Bookmarks
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.playback.MixStart
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.SleepTimer
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearRemoteAction
import de.kleinabersmart.earloft.core.wearsync.WearRemoteBookDto
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommand
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommandResult
import de.kleinabersmart.earloft.core.wearsync.WearRemoteEpisodesRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteEpisodesResult
import de.kleinabersmart.earloft.core.wearsync.WearRemoteListKind
import de.kleinabersmart.earloft.core.wearsync.WearRemoteOutcome
import de.kleinabersmart.earloft.core.wearsync.WearRemotePlayRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteTrackDto
import de.kleinabersmart.earloft.core.wearsync.WearRemoteTracksRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteTracksResult
import de.kleinabersmart.earloft.core.wearsync.sendPayload
import de.kleinabersmart.earloft.ui.spoken.BookLauncher
import de.kleinabersmart.earloft.ui.spoken.bookmarkTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** A track list of the phone with its name (album, playlist, favorites, everything). */
internal class RemoteTrackList(val title: String, val songs: List<Song>)

/**
 * Executes what the watch tells the phone to do (Wear concept 15): control commands, "play this list" and showing the
 * tracks of a list. Everything goes through the [PlaybackConnection] or the [BookLauncher], i.e. like an
 * interaction in the app itself.
 */
@Singleton
class WearRemoteHandler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playback: PlaybackConnection,
    private val library: LibraryRepository,
    private val playlists: PlaylistRepository,
    private val favorites: FavoritesRepository,
    private val messageClient: MessageClient,
    private val books: BookRepository,
    private val podcasts: PodcastRepository,
    private val continueListening: ContinueListening,
    private val bookLauncher: BookLauncher,
    private val bookmarks: Bookmarks,
) {
    /** [nodeId]: the watch that sent [command]; it gets the outcome if it asked for one ([WearRemoteCommand.requestId]). */
    suspend fun command(command: WearRemoteCommand, nodeId: String) {
        when (command.action) {
            WearRemoteAction.PLAY_PAUSE -> playback.togglePlayPause()
            WearRemoteAction.NEXT -> playback.next()
            WearRemoteAction.PREVIOUS -> playback.previous()
            WearRemoteAction.TOGGLE_SHUFFLE -> playback.toggleShuffle()
            WearRemoteAction.SEEK -> seek(command.value.coerceAtLeast(0))
            WearRemoteAction.SKIP_BACK -> playback.skipBack()
            WearRemoteAction.SKIP_FORWARD -> playback.skipForward()
            // Bounded: while casting every step starts a coroutine (review2 J82); no crown turn has more.
            WearRemoteAction.VOLUME_STEPS -> changeVolume(command.value.coerceIn(-MAX_VOLUME_STEPS, MAX_VOLUME_STEPS).toInt())
            WearRemoteAction.CYCLE_REPEAT -> playback.cycleRepeatMode()
            // The sleep timer belongs on the main thread; the watch's messages arrive on another one.
            WearRemoteAction.SLEEP_TIMER_START -> withContext(Dispatchers.Main) {
                playback.startSleepTimer(command.value.toInt().coerceIn(1, SleepTimer.MAX_MINUTES))
            }
            WearRemoteAction.SLEEP_TIMER_TO_END -> withContext(Dispatchers.Main) { playback.startSleepTimerToEnd() }
            WearRemoteAction.SLEEP_TIMER_CANCEL -> withContext(Dispatchers.Main) { playback.cancelSleepTimer() }
            WearRemoteAction.ADD_BOOKMARK -> addBookmark { reply(nodeId, command, it) }
            // As the session's button: the song playing stays, the mix replaces what follows.
            WearRemoteAction.START_MIX -> reply(nodeId, command, playback.startMix().toResult())
        }
    }

    /**
     * The watch confirms only after this answer; before, it said "saved" or "started" as soon as the command was out, also when the
     * phone then found no book or nothing matching (review6 9.19 R14).
     */
    private suspend fun reply(nodeId: String, command: WearRemoteCommand, result: Pair<WearRemoteOutcome, Int>) {
        Log.d(TAG, "${command.action} from the watch: ${result.first}")
        val requestId = command.requestId ?: return
        messageClient.sendPayload(
            nodeId,
            WearPaths.REMOTE_COMMAND_RESULT,
            WearCodec.encode(WearRemoteCommandResult(requestId, result.first, result.second)),
        )
    }

    /**
     * As the bookmark button in the player: at the position playing now, named with chapter and time. [answer] comes as soon as it
     * is stored, before Audiobookshelf is told, which can take as long as the server needs.
     */
    private suspend fun addBookmark(answer: suspend (Pair<WearRemoteOutcome, Int>) -> Unit) {
        val spoken = playback.state.value.spoken ?: return answer(WearRemoteOutcome.NOT_STARTED to 0)
        val positionInTrack = withContext(Dispatchers.Main) { playback.currentPositionMs }
        val timeline = books.timeline(spoken.bookId)
        // Without a timeline the book's files are unknown; then there is nothing to name or locate.
        if (timeline == null) {
            Log.w(TAG, "Bookmark from the watch: no timeline for ${spoken.bookId}")
            return answer(WearRemoteOutcome.FAILED to 0)
        }
        val position = timeline.toBookPosition(spoken.trackIndex, positionInTrack)
        val id = bookmarks.add(spoken.bookId, position, bookmarkTitle(context.resources, timeline, position), report = false)
        answer((if (id != null) WearRemoteOutcome.DONE else WearRemoteOutcome.FAILED) to 0)
        id?.let { bookmarks.push(it) }
    }

    /** For books the target is a position in the whole book; the timeline finds the matching file. */
    private suspend fun seek(positionMs: Long) {
        val bookId = playback.state.value.spoken?.bookId
        val target = bookId?.let { books.timeline(it) }?.locate(positionMs)
        if (target != null) playback.seekToTrack(target.trackIndex, target.offsetMs) else playback.seekTo(positionMs)
    }

    suspend fun play(request: WearRemotePlayRequest) {
        if (request.kind == WearRemoteListKind.CONTINUE) {
            request.refId?.let { bookLauncher.playConfirmed(it) }
            return
        }
        val list = resolve(request.kind, request.refId)
        if (list == null || list.songs.isEmpty()) {
            Log.w(TAG, "Play ${request.kind}/${request.refId}: no tracks")
            return
        }
        val byId = request.startSongId?.let { id -> list.songs.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        // If the list has shifted in the meantime, the track counts, not the position.
        val startIndex = request.startIndex.takeIf { it in list.songs.indices && (request.startSongId == null || list.songs[it].id == request.startSongId) }
            ?: byId
            ?: 0
        playback.play(list.songs, startIndex, request.shuffle)
    }

    /** Replies to the watch [nodeId] with the list's tracks (gzip, at most [WearRemoteTracksResult.MAX_TRACKS]). */
    suspend fun sendTracks(nodeId: String, request: WearRemoteTracksRequest) {
        val list = resolve(request.kind, request.refId)
        val result = if (list == null) {
            WearRemoteTracksResult(request.requestId, found = false)
        } else {
            WearRemoteTracksResult(
                requestId = request.requestId,
                title = list.title,
                tracks = list.songs.take(WearRemoteTracksResult.MAX_TRACKS).map { WearRemoteTrackDto(it.id, it.title, it.artist) },
                truncated = list.songs.size > WearRemoteTracksResult.MAX_TRACKS,
            )
        }
        messageClient.sendPayload(nodeId, WearPaths.REMOTE_TRACKS_RESULT, WearCodec.encodeCompressed(result))
    }

    /**
     * Replies to the watch [nodeId] with a subscription's episodes (Wear concept 17): started ones first, then the newest
     * [WearRemoteEpisodesResult.MAX_NEWEST].
     */
    suspend fun sendEpisodes(nodeId: String, request: WearRemoteEpisodesRequest) {
        val result = if (request.feedId == WearRemoteEpisodesRequest.QUEUE_FEED_ID) {
            WearRemoteEpisodesResult(request.requestId, episodes = remoteQueue(continueListening.episodes.first()))
        } else {
            val feed = podcasts.feed(request.feedId).first()
            if (feed == null) {
                WearRemoteEpisodesResult(request.requestId, found = false)
            } else {
                WearRemoteEpisodesResult(
                    requestId = request.requestId,
                    title = feed.title,
                    episodes = remoteEpisodes(podcasts.episodes(request.feedId).first(), WearRemoteEpisodesResult.MAX_NEWEST),
                )
            }
        }
        messageClient.sendPayload(nodeId, WearPaths.REMOTE_EPISODES_RESULT, WearCodec.encodeCompressed(result))
    }

    /** `null` if the album or playlist doesn't exist (any more). */
    internal suspend fun resolve(kind: WearRemoteListKind, refId: Long?): RemoteTrackList? = when (kind) {
        WearRemoteListKind.ALBUM -> refId?.let { library.album(it).first() }?.let { RemoteTrackList(it.album.title, it.songs) }
        WearRemoteListKind.PLAYLIST -> refId?.let { playlists.playlist(it).first() }
            ?.let { details -> RemoteTrackList(details.playlist.name, details.entries.map { it.song }) }
        WearRemoteListKind.FAVORITES -> RemoteTrackList("", favorites.favorites().first())
        WearRemoteListKind.ALL -> RemoteTrackList("", library.songs().first())
        // Books and episodes aren't songs; [play] plays them via the [BookLauncher].
        WearRemoteListKind.CONTINUE -> null
    }

    /** While casting the crown sets the cast device's volume, otherwise the phone's (review G50). */
    private fun changeVolume(steps: Int) {
        if (playback.state.value.isRemote) {
            repeat(abs(steps)) { playback.changeRemoteVolume(up = steps > 0) }
            return
        }
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + steps).coerceIn(0, max)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }

    private companion object {
        const val TAG = "WearRemoteHandler"
        const val MAX_VOLUME_STEPS = 25L
    }
}

private fun MixStart.toResult(): Pair<WearRemoteOutcome, Int> = when (this) {
    is MixStart.Queued -> WearRemoteOutcome.DONE to count
    MixStart.Empty -> WearRemoteOutcome.EMPTY to 0
    MixStart.Failed -> WearRemoteOutcome.FAILED to 0
    MixStart.NotStarted -> WearRemoteOutcome.NOT_STARTED to 0
}

/** Started and not fully played. */
private val BookWithProgress.isStarted: Boolean get() = progress?.let { !it.finished && it.positionMs > 0 } == true

/** Started ones first (most recently played in front), then the rest in its order. */
private fun List<BookWithProgress>.startedFirst(): List<BookWithProgress> {
    val (started, rest) = partition { it.isStarted }
    return started.sortedByDescending { it.progress?.updatedAt ?: 0 } + rest
}

private fun BookWithProgress.toRemote() = WearRemoteBookDto(
    id = book.id,
    title = book.title,
    author = book.author,
    serverId = book.serverId,
    remoteId = book.remoteId,
    started = isStarted,
    // For episodes the time they were added is their publication; for books it says nothing.
    publishedAt = book.addedAt.takeIf { it > 0 && book.kind == BookKind.EPISODE },
    durationMs = book.durationMs.takeIf { it > 0 },
)

/** Audiobooks for the watch's library index (Wear concept 17): started ones first, then in the phone's order. */
internal fun remoteBooks(books: List<BookWithProgress>): List<WearRemoteBookDto> = books.startedFirst().map { it.toRemote() }

/** The podcast queue ([episodes] already in its order) for the watch; at most [MAX_QUEUE] episodes. */
internal fun remoteQueue(episodes: List<BookWithProgress>): List<WearRemoteBookDto> =
    episodes.take(MAX_QUEUE).map { it.toRemote() }

private const val MAX_QUEUE = 50

/**
 * A subscription's episodes for the watch: all started ones (most recently played in front), then the newest [newest] of the rest.
 * [episodes] come newest first.
 */
internal fun remoteEpisodes(episodes: List<BookWithProgress>, newest: Int): List<WearRemoteBookDto> {
    val (started, rest) = episodes.partition { it.isStarted }
    return (started.startedFirst() + rest.take(newest)).map { it.toRemote() }
}
