package de.kleinabersmart.earloft.core.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps

/**
 * Audiobooks and episodes use different skip distances than music, configurable per area (concept 12.4). Media3
 * only knows one pair per player; that's why this wrapper answers [getSeekBackIncrement], [getSeekForwardIncrement],
 * [seekBack] and [seekForward] depending on the current item. Notification, Android Auto, widget and app all talk to
 * the session and thus to this player.
 *
 * If the skip distances change (different item, new setting), it reports this to its listeners: the session passes it on to the
 * controllers, which would otherwise calculate with the old distance (the app briefly showed a wrong position after seeking).
 *
 * The current chapter ([chapterTitle]) is put in the player's metadata before the author ("Chapter 12 · Author"), i.e. in
 * notification, lock screen and Android Auto, and its image ([showChapter]) in place of the cover. The app reads the items' metadata
 * and sees none of this.
 */
@OptIn(UnstableApi::class)
internal class SpokenAwarePlayer(player: Player) : ForwardingPlayer(player) {

    /** From the settings; only set on the main thread. */
    var bookSteps: SeekSteps = SeekSteps.DEFAULT
        set(value) {
            field = value
            reportIncrements()
        }
    var podcastSteps: SeekSteps = SeekSteps.DEFAULT
        set(value) {
            field = value
            reportIncrements()
        }

    /**
     * Seeks by the given milliseconds from the current position in the loaded book, also to files the player doesn't hold: while casting it holds
     * only a window of a book with many files (review5 P13). `false` if that is not possible. Main thread.
     */
    var bookSeek: ((deltaMs: Long) -> Boolean)? = null

    /**
     * Seeks to the start of the loaded book's first file, also when the player holds only a window of it ([bookSeek]). `false` if
     * that is not possible. Main thread.
     */
    var bookStart: (() -> Boolean)? = null

    /**
     * Runs an append without an index ("add to queue" from the app, Android Auto or the watch), so the shuffle order puts the
     * titles at its end ([ShuffleArranger.appendingToEnd], review8 I1). Main thread.
     */
    var appendToEnd: (add: () -> Unit) -> Unit = { it() }

    /** Chapter of the current book or episode ([showChapter]). */
    private var chapterTitle: String? = null
    private var chapterArt: Uri? = null

    /** Shows the chapter [title] and, if it has one, its image [art]; `null` without a chapter. Main thread. */
    fun showChapter(title: String?, art: Uri? = null) {
        if (chapterTitle == title && chapterArt == art) return
        chapterTitle = title
        chapterArt = art
        reportMetadata()
    }

    /**
     * Metadata from the underlying player (new item, tags from the file) reaches the listeners without the chapter. This
     * listener is always registered last there (see [addListener]) and reports it afterwards with the chapter.
     */
    private val chapterRedispatch = object : Player.Listener {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (chapterTitle != null && currentMediaItem?.isSpoken == true) reportMetadata()
        }
    }

    /** The listeners registered here (they are forwarded to the underlying player); main thread. */
    private val listeners = LinkedHashSet<Player.Listener>()
    private var reportedBack = seekBackIncrement
    private var reportedForward = seekForwardIncrement

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = reportIncrements()
        })
    }

    /** Skip distances of the current item; `null` for music. */
    val currentSteps: SeekSteps?
        get() {
            val item = currentMediaItem?.takeIf { it.isSpoken } ?: return null
            return if (item.isEpisode) podcastSteps else bookSteps
        }

    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        listeners += listener
        wrappedPlayer.removeListener(chapterRedispatch)
        wrappedPlayer.addListener(chapterRedispatch)
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners -= listener
    }

    private fun reportMetadata() {
        val metadata = mediaMetadata
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        listeners.toList().forEach { it.onMediaMetadataChanged(metadata) }
        listeners.toList().forEach { it.onEvents(this, events) }
    }

    override fun getMediaMetadata(): MediaMetadata = withChapter(super.getMediaMetadata())

    private fun withChapter(metadata: MediaMetadata): MediaMetadata {
        val chapter = chapterTitle ?: return metadata
        if (currentMediaItem?.isSpoken != true) return metadata
        val subtitle = listOfNotNull(chapter, metadata.artist?.toString()?.takeIf { it.isNotBlank() }).joinToString(" · ")
        return metadata.buildUpon().setArtist(subtitle).setSubtitle(subtitle)
            // A cover embedded in the file would win over the address.
            .apply { chapterArt?.let { setArtworkUri(it).setArtworkData(null, null) } }
            .build()
    }

    override fun addMediaItem(mediaItem: MediaItem) = appendToEnd { super.addMediaItem(mediaItem) }

    override fun addMediaItems(mediaItems: List<MediaItem>) = appendToEnd { super.addMediaItems(mediaItems) }

    override fun getSeekBackIncrement(): Long = currentSteps?.backMs ?: super.getSeekBackIncrement()

    override fun getSeekForwardIncrement(): Long = currentSteps?.forwardMs ?: super.getSeekForwardIncrement()

    /**
     * Media3 calls this to play on after the end ("Play" in the app, headset button, notification, Auto). For a book of several files
     * that is its last file, whose end is where it is: it would play the last minutes again and lift "finished". A finished book
     * begins from the start, as from the book page (concept 12.3, review6 X39). Episodes and music keep what Media3 does. While casting
     * a book of many files, the first item is only the start of the window: [bookStart] loads the first file (review6 9.3).
     */
    override fun seekToDefaultPosition() {
        val item = currentMediaItem
        if (playbackState == Player.STATE_ENDED && item != null && item.isSpoken && !item.isEpisode) {
            if (bookStart?.invoke() != true) seekTo(0, 0L)
        } else {
            super.seekToDefaultPosition()
        }
    }

    override fun seekBack() {
        currentSteps?.let { seekByMs(-it.backMs) } ?: super.seekBack()
    }

    override fun seekForward() {
        currentSteps?.let { seekByMs(it.forwardMs) } ?: super.seekForward()
    }

    private fun reportIncrements() {
        val back = seekBackIncrement
        val forward = seekForwardIncrement
        val events = FlagSet.Builder()
        if (back != reportedBack) {
            reportedBack = back
            events.add(Player.EVENT_SEEK_BACK_INCREMENT_CHANGED)
            listeners.toList().forEach { it.onSeekBackIncrementChanged(back) }
        }
        if (forward != reportedForward) {
            reportedForward = forward
            events.add(Player.EVENT_SEEK_FORWARD_INCREMENT_CHANGED)
            listeners.toList().forEach { it.onSeekForwardIncrementChanged(forward) }
        }
        val flags = events.build()
        if (flags.size() > 0) listeners.toList().forEach { it.onEvents(this, Player.Events(flags)) }
    }

    /** Also seeks across file boundaries (audiobook made of several MP3 files), beyond the player's window too ([bookSeek]). */
    private fun seekByMs(deltaMs: Long) {
        val target = currentPosition + deltaMs
        // Not prepared yet (restored after an app start): the length from the library, otherwise the skip would lead behind the file's end.
        val duration = duration.takeIf { it != C.TIME_UNSET } ?: currentMediaItem?.mediaMetadata?.durationMs ?: C.TIME_UNSET
        val beyondFile = target < 0 || (duration != C.TIME_UNSET && target > duration)
        val neighbor = if (target < 0) hasPreviousMediaItem() else hasNextMediaItem()
        if (beyondFile && !neighbor && bookSeek?.invoke(deltaMs) == true) return
        when {
            target < 0 && hasPreviousMediaItem() -> {
                val previousDuration = getMediaItemAt(currentMediaItemIndex - 1).mediaMetadata.durationMs
                if (previousDuration != null) {
                    seekTo(currentMediaItemIndex - 1, (previousDuration + target).coerceAtLeast(0))
                } else {
                    seekTo(0)
                }
            }
            duration != C.TIME_UNSET && target > duration && hasNextMediaItem() ->
                seekTo(currentMediaItemIndex + 1, target - duration)
            else -> seekTo(target.coerceIn(0, duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE))
        }
    }
}
