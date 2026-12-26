package de.kleinabersmart.earloft.core.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Optional replacement for the session's player. The phone app uses it to wrap Chromecast around the local
 * ExoPlayer; without a binding (watch) the session plays the ExoPlayer directly.
 */
interface SessionPlayerFactory {

    /** Main thread. The returned player takes over [localPlayer], also on `release()`. */
    fun create(context: Context, localPlayer: ExoPlayer): Player

    /**
     * Before songs from a controller enter the queue: those that [player] can currently play
     * (e.g. without purely local songs while casting). Main thread, may suspend.
     */
    suspend fun playableSongIds(player: Player, songIds: Collection<Long>): Set<Long> = songIds.toSet()

    /** Main thread, may suspend. Like [playableSongIds] for the current player, but without telling the user about the others. */
    suspend fun playableNow(songIds: Collection<Long>): Set<Long> = songIds.toSet()

    /**
     * Main thread. Whether the current player can play the book or episode [items] from [startIndex] on (cast: the receiver can load
     * that file; one from the device only in a format it knows and with the phone on the Wi-Fi). If not, the factory tells the user
     * why, and the caller keeps what is loaded instead of sending something the receiver drops after 20 s (C1, 2026-12-15).
     */
    fun canPlaySpoken(items: List<MediaItem>, startIndex: Int): Boolean = true

    /**
     * Maximum number of titles [player] holds in total (cast: size of one message, including the status); see [queueWindow] and
     * [roomIn]. Anything beyond that the factory holds back and hands over later ([onQueueReplaced], [appendPending]).
     */
    fun maxQueueSize(player: Player): Int = Int.MAX_VALUE

    /**
     * Main thread. A new queue was set; what didn't fit is in [before] (before the
     * window) and [after] (after it). Both empty if everything fit.
     */
    fun onQueueReplaced(before: List<MediaItem>, after: List<MediaItem>) = Unit

    /**
     * Main thread, once per start a controller asks for. The shuffle the new music queue starts with on [player]: its own; while
     * casting the one the start asked for ([setRemoteShuffle]), otherwise the phone's, since the cast player knows none
     * ([onRemoteMusicQueue]). The request is used up, also if the start is refused afterwards.
     */
    fun takeStartShuffle(player: Player): Boolean = player.shuffleModeEnabled

    /**
     * Main thread. While casting: the shuffle for the music queue the app starts next, as starting one with or without "Shuffle" sets
     * it on the phone; otherwise nothing. The cast player would drop the command (it knows no shuffle). It becomes the phone's only
     * once the start goes through ([onRemoteMusicQueue]): a start the receiver can't play keeps the shuffle of the queue that stays.
     */
    fun setRemoteShuffle(shuffle: Boolean) = Unit

    /**
     * Main thread. While casting: the music queue no longer plays shuffled (a mix replaced what follows the current title: the app's
     * "Start mix", [SessionMix] for the car and the watch);
     * back on the phone and after a restart it comes in the receiver's order with shuffle off. Otherwise nothing.
     */
    fun endRemoteShuffle() = Unit

    /**
     * Main thread. Shuffle switched while casting music (`music_improvements.md` B3): the cast player knows none, so the factory puts
     * the titles still to come in a new order on the receiver and reports the new shuffle. `false` if it doesn't handle it (not
     * casting, a book or episode playing): then the player's own shuffle applies.
     */
    fun switchRemoteShuffle(): Boolean = false

    /**
     * Main thread. A music queue starts while casting: [listOrder] is it in list order, [shuffle] whether it plays shuffled (the
     * receiver then gets it shuffled, [sessionWindow]). Back on the phone it comes in this order and with this shuffle (concept 7.5,
     * E11), also when it was only started while casting (C3, 2026-12-15).
     */
    fun onRemoteMusicQueue(listOrder: List<MediaItem>, shuffle: Boolean) = Unit

    /** Main thread. If titles are still held back, new titles belong at their end ([appendPending]) instead of directly in the player. */
    fun hasPendingItems(): Boolean = false

    /** Main thread. Appends [items] after the held-back titles. */
    fun appendPending(items: List<MediaItem>) = Unit

    /**
     * Main thread. The whole queue in its order while titles are held back (before and after the player's window), e.g. for
     * saving it as a playlist; `null` if the player holds the whole queue.
     */
    fun fullQueue(): List<MediaItem>? = null

    /**
     * Main thread. While casting: the whole queue in the order the phone gets it back when switching to it (titles held back
     * included, shuffled hand-overs in list order), and the index of the current title in it; `null` if the player isn't casting or
     * holds nothing. The service saves it on every change, since the player only holds the receiver's window.
     */
    fun remoteQueue(): Pair<List<MediaItem>, Int>? = null

    /** Main thread. [listener] runs when only the held-back titles change, which the player's timeline doesn't report. */
    fun setHeldBackListener(listener: (() -> Unit)?) = Unit

    /**
     * Main thread. [removeFromPlayer] removes titles whose song is no longer in the library ([isMissing]) from the player. That is
     * no clearing of the queue by the user: the held-back titles stay, only the missing ones among them go too (review4 8.6 Y9).
     */
    fun removeMissing(isMissing: (MediaItem) -> Boolean, removeFromPlayer: () -> Unit) = removeFromPlayer()

    /**
     * Main thread. Whether the player has just rejoined a running cast session, so its receiver may not have reported its titles
     * yet: only then is resuming playback worth waiting for them, not for every empty receiver (review5 C4).
     */
    fun justRejoined(): Boolean = false

    /**
     * Main thread. The service ends and has released the player from [create]: the factory lets go of it and of everything that
     * still listens for it (review4 T13); the next [create] starts afresh.
     */
    fun release() = Unit
}

/** How many more titles [player] can take ([SessionPlayerFactory.maxQueueSize] minus the existing ones). */
fun SessionPlayerFactory?.roomIn(player: Player): Int {
    val max = this?.maxQueueSize(player) ?: Int.MAX_VALUE
    return if (max == Int.MAX_VALUE) max else (max - player.mediaItemCount).coerceAtLeast(0)
}
