package de.kleinabersmart.earloft.core.download

import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat

/**
 * The one notification channel of all downloads (music, episodes, books). Created where it is needed: by the workers before
 * their first notification and by the notification settings, which link to the channel's page in the Android settings.
 */
object DownloadChannel {
    const val ID = "downloads"

    fun create(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.download_channel_name))
                .build(),
        )
    }
}
