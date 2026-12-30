package de.kleinabersmart.earloft.core.playback

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.R as SessionR

/**
 * Plays what the player holds, for a tap outside the app's own UI (e.g. a tile) while the app may be in the background: a play key for
 * the [PlaybackService], as from headphones. `play()` from a controller would be refused there on Android 17
 * ([enterForegroundForPlayKey]).
 *
 * Only with something to play: a service started like this has to get into the foreground, otherwise the system ends the app.
 *
 * @throws IllegalStateException if the system doesn't allow the start from the background (Android 12+).
 */
fun startPlaybackFromBackground(context: Context) {
    val playKey = Intent(Intent.ACTION_MEDIA_BUTTON)
        .setClass(context, PlaybackService::class.java)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
    ContextCompat.startForegroundService(context, playKey)
}

/** Whether the service was started by a key that can start playback (headphones, widget, tile). */
internal fun Intent.isPlayKey(): Boolean {
    if (action != Intent.ACTION_MEDIA_BUTTON) return false
    val key = IntentCompat.getParcelableExtra(this, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
    return key.action == KeyEvent.ACTION_DOWN && key.keyCode in PLAY_KEYS
}

/**
 * Brings the service into the foreground before Media3 handles a play key. From Android 17 on, an app in the background only gets the audio
 * focus with a service that already is in the foreground; Media3 asks for the focus first and shows its notification afterwards, so the
 * first tap was refused and nothing played. The notification here has Media3's ID and channel and is replaced by its own right away.
 *
 * @return whether the service went into the foreground here; the caller then has to take care that it leaves it if nothing plays.
 */
@OptIn(UnstableApi::class)
internal fun Service.enterForegroundForPlayKey(session: MediaSession): Boolean {
    if (Build.VERSION.SDK_INT < AUDIO_HARDENING_SDK) return false
    // 0: not in the foreground.
    if (foregroundServiceType != 0) return false
    val channelId = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
    val manager = NotificationManagerCompat.from(this)
    if (manager.getNotificationChannelCompat(channelId) == null) {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(channelId, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID))
                .build(),
        )
    }
    val notification = NotificationCompat.Builder(this, channelId)
        .setSmallIcon(SessionR.drawable.media3_notification_small_icon)
        .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .build()
    return try {
        ServiceCompat.startForeground(
            this,
            DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        true
    } catch (e: IllegalStateException) {
        // Not allowed from the background (Android 12+); Media3 then tries it its own way.
        Log.w("BackgroundStart", "Not in the foreground for the play key", e)
        false
    }
}

private val PLAY_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)

/** Android 17: no audio focus and no sound for apps in the background without a foreground service. */
private const val AUDIO_HARDENING_SDK = 37
