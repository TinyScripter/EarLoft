package de.kleinabersmart.earloft.cast

import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import de.kleinabersmart.earloft.core.data.repository.CastFormats
import de.kleinabersmart.earloft.core.data.repository.CastMedia

/**
 * Listens to the receiver's own error messages, which Media3's cast player doesn't pass on: [onBrokenOff] when it ends a title with a
 * decoding error, with the title's format ([isOggBreakOff], [retryAfterBreakOff]). An unreachable server or an expired address has
 * another code. The message comes while the title is still the current one, shortly before the next one starts, and twice (seen on a
 * "Google Home", 2026-12-29). [onStatus]: with every status. Main thread.
 */
internal class BreakOffWatch(
    private val onBrokenOff: (contentType: String?, itemId: Int?) -> Unit,
    private val onStatus: (ReceiverTitle) -> Unit,
) {
    private var client: RemoteMediaClient? = null

    private val callback = object : RemoteMediaClient.Callback() {
        override fun onMediaError(error: MediaError) {
            if (error.detailedErrorCode != MediaError.DetailedErrorCode.MEDIA_DECODE) return
            onBrokenOff(client?.mediaInfo?.contentType, client?.mediaStatus?.currentItemId)
        }

        override fun onStatusUpdated() {
            val client = client ?: return
            onStatus(
                ReceiverTitle(
                    contentId = client.mediaInfo?.contentId,
                    itemId = client.mediaStatus?.currentItemId,
                    started = client.isPlaying || client.isPaused,
                    positionMs = client.approximateStreamPosition,
                ),
            )
        }
    }

    /** Listens to [client] instead of the previous one. */
    fun follow(client: RemoteMediaClient?) {
        stop()
        this.client = client
        client?.registerCallback(callback)
    }

    fun stop() {
        client?.unregisterCallback(callback)
        client = null
    }
}

/** The receiver's current title: its media ID and item ID, whether it has [started] (it plays or is paused, no longer loads), and where. */
internal class ReceiverTitle(val contentId: String?, val itemId: Int?, val started: Boolean, val positionMs: Long)

/** Whether a decoding error on a title of format [contentType] means that the receiver can't play Ogg to the end. */
internal fun isOggBreakOff(contentType: String?): Boolean = CastFormats.isOgg(contentType?.lowercase())

/** How a converted song goes out again after the receiver has broken it off ([retryAfterBreakOff]). */
internal enum class BreakOffRetry { CONVERTED, ORIGINAL }

/**
 * A song the server converts while sending has no byte ranges. A "Google Home" then breaks it off with a decoding error as soon as it
 * is to play from a position it doesn't hold: a jump back, or far ahead (measured 2026-12-29). Loaded again at that position it plays
 * if the server has it converted by now ([de.kleinabersmart.earloft.core.data.repository.CastConversion.reloadable]); if not, or if
 * that has been tried ([again]), the original file does, on some receivers without its last seconds ([breaksOffOgg]). From its
 * beginning ([fromStart]: "previous" restarts the song) every converted song can be loaded again.
 *
 * [media]: the song's current address, [contentType]: what the receiver was playing. `null`: nothing to try, the next title plays.
 */
internal fun retryAfterBreakOff(media: CastMedia?, contentType: String?, again: Boolean, fromStart: Boolean): BreakOffRetry? {
    val conversion = media?.conversion ?: return null
    // The receiver still had the song from another address, for example the original.
    if (!media.mimeType.equals(contentType, ignoreCase = true)) return null
    return when {
        (conversion.reloadable || fromStart) && !again -> BreakOffRetry.CONVERTED
        conversion.original != null -> BreakOffRetry.ORIGINAL
        else -> null
    }
}
