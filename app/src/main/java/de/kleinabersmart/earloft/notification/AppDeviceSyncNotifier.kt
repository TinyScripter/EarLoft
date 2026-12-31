package de.kleinabersmart.earloft.notification

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.MainActivity
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncNotifier
import de.kleinabersmart.earloft.core.data.devicesync.DriveChannel
import de.kleinabersmart.earloft.withLaunchId
import javax.inject.Inject
import javax.inject.Singleton
import de.kleinabersmart.earloft.core.ui.R as UiR

/**
 * "Sign in again" for the sync between devices (`sync_konzept.md` 4.1, 6): one notification per channel; a tap opens Settings →
 * Sync and backup → Sync between devices, where the status row asks Google for the consent or shows the gpodder account.
 */
@Singleton
class AppDeviceSyncNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DeviceSyncNotifier {

    // areNotificationsEnabled() also covers the missing POST_NOTIFICATIONS permission.
    @SuppressLint("MissingPermission")
    override fun loginNeeded(channelId: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        createChannel(context)
        val drive = channelId == DriveChannel.ID
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_DEVICE_SYNC, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .withLaunchId()
        val pending = PendingIntent.getActivity(
            context, notificationId(channelId), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = context.getString(if (drive) R.string.device_sync_notify_drive else R.string.device_sync_notify_gpodder)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_earloft)
            .setContentTitle(context.getString(R.string.device_sync_notify_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        manager.notify(notificationId(channelId), notification)
    }

    override fun loginFixed(channelId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(channelId))
    }

    private fun notificationId(channelId: String): Int = NOTIFICATION_ID_BASE + if (channelId == DriveChannel.ID) 0 else 1

    companion object {
        /** Opens Settings → Sync and backup → Sync between devices. */
        const val EXTRA_OPEN_DEVICE_SYNC = "de.kleinabersmart.earloft.OPEN_DEVICE_SYNC"
        const val CHANNEL_ID = "device_sync"
        private const val NOTIFICATION_ID_BASE = 0x4453

        /** With sound: unlike the other notices, the sync stays paused until the user acts. */
        fun createChannel(context: Context) {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(context.getString(UiR.string.settings_device_sync))
                    .build(),
            )
        }
    }
}
