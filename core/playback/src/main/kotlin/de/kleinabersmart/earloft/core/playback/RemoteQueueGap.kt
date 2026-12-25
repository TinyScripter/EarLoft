package de.kleinabersmart.earloft.core.playback

import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Between two episodes the cast receiver's queue is empty for a moment. Media3 takes the notification and with it the foreground
 * state away as soon as it sees the empty queue, and with a locked phone the service may not go back to the foreground for the next
 * episode: the system stopped it after about a minute and the cast session ended with it (measured on the device, review11 R11-22).
 * So the notification stays as it is during the gap ([holdsNotification]), for at most [MAX_GAP_MS]; afterwards [onOver] has it
 * updated: to the next episode, or removed if nothing followed. Listens to [player] itself, on the main thread like [scope].
 */
internal class RemoteQueueGap(
    private val player: Player,
    private val scope: CoroutineScope,
    private val onOver: () -> Unit,
) : Player.Listener {

    private var empty = false
    private var holding: Job? = null

    /** Whether updates of the notification are left out for now. Not once [scope] is cancelled: nothing would end the holding. */
    val holdsNotification: Boolean get() = holding?.isActive == true

    override fun onTimelineChanged(timeline: Timeline, reason: Int) = update(timeline.isEmpty)

    override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = update(player.currentTimeline.isEmpty)

    private fun update(queueEmpty: Boolean) {
        val gap = queueEmpty && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        if (gap == empty) return
        empty = gap
        if (gap) hold(MAX_GAP_MS) else if (holdsNotification) hold(SETTLE_MS)
    }

    private fun hold(durationMs: Long) {
        holding?.cancel()
        holding = scope.launch {
            delay(durationMs)
            holding = null
            onOver()
        }
    }

    internal companion object {
        /** Loading the next episode took about a second; with a slow server and a sleepy phone it may take longer. */
        const val MAX_GAP_MS = 20_000L

        /**
         * Media3 decides from a controller that learns of the queue a little later than the player: when it sees the empty queue, the
         * player may already have the next episode (measured: refilled within 20 ms).
         */
        const val SETTLE_MS = 1_000L
    }
}
