package de.kleinabersmart.earloft.core.playback

import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi

/**
 * After an app start the last queue is loaded but not prepared ([PlaybackService.onCreate] → `restoreQueue`). Media3 doesn't know yet
 * whether such an item is seekable and withholds the commands to seek in it; controllers then drop the call without a word: the
 * handle of the seek bar jumped back, and a book's skip buttons did nothing until the first "play". The player itself takes such a
 * seek and starts there once it is prepared, so this wrapper offers the commands until the item is known.
 *
 * The cast-capable player drops them as well, but not a seek to an item of the queue: such seeks go to the current item's index.
 * Therefore directly around the player, below [SpokenAwarePlayer], whose skip buttons end up here.
 *
 * Not while casting: the receiver decides there.
 */
@OptIn(UnstableApi::class)
internal class UnpreparedSeekPlayer(player: Player) : ForwardingPlayer(player) {

    /** The listeners registered here and what was registered for them at the wrapped player; main thread. */
    private val listeners = LinkedHashMap<Player.Listener, Player.Listener>()
    private val window = Timeline.Window()
    private var reported = availableCommands

    init {
        // Registered first, so the listeners below know the commands before their `onEvents`. A change is found here and not only
        // where the wrapped player reports one: an item that turns out not to be seekable changes nothing for that player.
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = reportCommands()
        })
    }

    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands()
        return if (isUnprepared()) commands.buildUpon().addAll(*SEEK_COMMANDS).build() else commands
    }

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun addListener(listener: Player.Listener) {
        if (listener in listeners) return
        val own = OwnCommandsListener(listener)
        listeners[listener] = own
        super.addListener(own)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    override fun seekTo(positionMs: Long) {
        if (isUnprepared()) super.seekTo(currentMediaItemIndex, positionMs) else super.seekTo(positionMs)
    }

    override fun seekBack() {
        if (isUnprepared()) seekBy(-seekBackIncrement) else super.seekBack()
    }

    override fun seekForward() {
        if (isUnprepared()) seekBy(seekForwardIncrement) else super.seekForward()
    }

    /** The length is only known from the library here. */
    private fun seekBy(deltaMs: Long) {
        val end = currentMediaItem?.mediaMetadata?.durationMs ?: Long.MAX_VALUE
        seekTo((currentPosition + deltaMs).coerceIn(0, maxOf(end, 0)))
    }

    /** The current item's real timeline is still unknown. */
    private fun isUnprepared(): Boolean {
        val timeline = currentTimeline
        val index = currentMediaItemIndex
        return index in 0 until timeline.windowCount &&
            timeline.getWindow(index, window).isPlaceholder &&
            deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL
    }

    private fun reportCommands() {
        val commands = availableCommands
        if (commands == reported) return
        reported = commands
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED).build())
        listeners.keys.toList().forEach { it.onAvailableCommandsChanged(commands) }
        listeners.keys.toList().forEach { it.onEvents(this, events) }
    }

    /** Passes everything on except the wrapped player's commands, see [reportCommands]. */
    private class OwnCommandsListener(listener: Player.Listener) : DelegatingListener(listener) {
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = Unit
    }

    private companion object {
        val SEEK_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
        )
    }
}
