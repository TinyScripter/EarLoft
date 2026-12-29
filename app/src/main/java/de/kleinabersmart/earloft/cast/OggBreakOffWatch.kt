package de.kleinabersmart.earloft.cast

import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import de.kleinabersmart.earloft.core.data.repository.CastFormats

/**
 * Listens to the receiver's own error messages, which Media3's cast player doesn't pass on: [onBrokenOff] when it ends an Ogg file
 * with a decoding error ([isOggBreakOff]). The message comes while the title is still the current one, about 0.7 s before the next one
 * starts, and twice (seen on a "Google Home", 2026-12-29). [onStatus]: the media ID and format of the current title with every
 * status. Main thread.
 */
internal class OggBreakOffWatch(
    private val onBrokenOff: () -> Unit,
    private val onStatus: (contentId: String?, contentType: String?) -> Unit,
) {
    private var client: RemoteMediaClient? = null

    private val callback = object : RemoteMediaClient.Callback() {
        override fun onMediaError(error: MediaError) {
            if (isOggBreakOff(error.detailedErrorCode, client?.mediaInfo?.contentType)) onBrokenOff()
        }

        override fun onStatusUpdated() {
            val media = client?.mediaInfo
            onStatus(media?.contentId, media?.contentType)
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

/**
 * Whether the receiver's error [code] on a title of format [contentType] means that it can't play Ogg to the end. Only the decoding
 * error counts: an unreachable server or an expired address says nothing about the format.
 */
internal fun isOggBreakOff(code: Int?, contentType: String?): Boolean =
    code == MediaError.DetailedErrorCode.MEDIA_DECODE && CastFormats.isOgg(contentType?.lowercase())
