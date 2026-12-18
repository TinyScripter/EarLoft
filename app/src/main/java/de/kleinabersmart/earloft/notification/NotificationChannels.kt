package de.kleinabersmart.earloft.notification

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.sync.LibraryScanWorker
import de.kleinabersmart.earloft.core.download.DownloadChannel
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.wear.WatchTransferWorker
import de.kleinabersmart.earloft.core.data.R as DataR
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.download.R as DownloadR
import de.kleinabersmart.earloft.core.ui.R as UiR

/** Section of the notification settings a channel appears in. */
enum class ChannelGroup { NEW_CONTENT, PROBLEMS, PROGRESS }

/**
 * Every notification channel of the phone app the user can set (Settings → General → Notifications); [title] is the channel's
 * name in the Android settings. Not here: the playback notification (Media3's own channel), which Android requires for playing
 * in the background, and the watch app's download channel.
 */
enum class AppChannel(
    val id: String,
    val group: ChannelGroup,
    @param:StringRes val title: Int,
    @param:StringRes val summary: Int,
    @param:DrawableRes val icon: Int,
) {
    NEW_MUSIC(
        AppNewContentNotifier.channelId(SpokenMode.MUSIC), ChannelGroup.NEW_CONTENT,
        AppNewContentNotifier.channelName(SpokenMode.MUSIC), R.string.notification_channel_new_music_summary, DesignR.drawable.ic_music_note,
    ),
    NEW_EPISODES(
        AppNewContentNotifier.channelId(SpokenMode.PODCASTS), ChannelGroup.NEW_CONTENT,
        AppNewContentNotifier.channelName(SpokenMode.PODCASTS), R.string.notification_channel_new_episodes_summary,
        DesignR.drawable.ic_playlist_play,
    ),
    NEW_BOOKS(
        AppNewContentNotifier.channelId(SpokenMode.BOOKS), ChannelGroup.NEW_CONTENT,
        AppNewContentNotifier.channelName(SpokenMode.BOOKS), R.string.notification_channel_new_books_summary, DesignR.drawable.ic_book,
    ),
    DEVICE_SYNC(
        AppDeviceSyncNotifier.CHANNEL_ID, ChannelGroup.PROBLEMS,
        UiR.string.settings_device_sync, R.string.notification_channel_device_sync_summary, DesignR.drawable.ic_sync,
    ),
    DOWNLOADS(
        DownloadChannel.ID, ChannelGroup.PROGRESS,
        DownloadR.string.download_channel_name, R.string.notification_channel_downloads_summary, DesignR.drawable.ic_download,
    ),
    LIBRARY_SCAN(
        LibraryScanWorker.CHANNEL_ID, ChannelGroup.PROGRESS,
        DataR.string.library_scan_channel_name, R.string.notification_channel_library_scan_summary, DesignR.drawable.ic_folder,
    ),
    WATCH_TRANSFER(
        WatchTransferWorker.CHANNEL_ID, ChannelGroup.PROGRESS,
        R.string.watch_transfer_channel, R.string.notification_channel_watch_transfer_summary, DesignR.drawable.ic_watch,
    ),
}

/**
 * How a channel is set in the Android settings, coarsened to what the settings page shows. The user changes it there; the app
 * can't raise a channel once it exists.
 */
enum class ChannelLevel { OFF, MINIMIZED, SILENT, SOUND, POP_UP }

fun channelLevel(importance: Int): ChannelLevel = when {
    importance <= NotificationManagerCompat.IMPORTANCE_NONE -> ChannelLevel.OFF
    importance == NotificationManagerCompat.IMPORTANCE_MIN -> ChannelLevel.MINIMIZED
    importance == NotificationManagerCompat.IMPORTANCE_LOW -> ChannelLevel.SILENT
    importance == NotificationManagerCompat.IMPORTANCE_DEFAULT -> ChannelLevel.SOUND
    else -> ChannelLevel.POP_UP
}

/**
 * The channels worth showing: those of hidden areas are left out like everything else of them (concept 6 "Areas"), the
 * transfer to the watch only where it ever shows a notification ([WatchTransferWorker.isUsed]). Long scans read music servers and
 * shares as well as audiobook shares, so their channel stays while either area is shown.
 */
fun shownChannels(areas: Collection<SpokenMode>, watchTransferUsed: Boolean): List<AppChannel> = AppChannel.entries.filter { channel ->
    when (channel) {
        AppChannel.NEW_MUSIC -> SpokenMode.MUSIC in areas
        AppChannel.LIBRARY_SCAN -> SpokenMode.MUSIC in areas || SpokenMode.BOOKS in areas
        AppChannel.NEW_EPISODES -> SpokenMode.PODCASTS in areas
        AppChannel.NEW_BOOKS -> SpokenMode.BOOKS in areas
        AppChannel.WATCH_TRANSFER -> watchTransferUsed
        AppChannel.DEVICE_SYNC, AppChannel.DOWNLOADS -> true
    }
}

/**
 * Creates every channel with the same name and importance its owner gives it before the first notification, so the settings
 * page can show and open each one. Creating an existing channel again only renews its name; what the user set stays. The transfer
 * to the watch only where it is used; elsewhere one created by an earlier version goes, it would only sit unused in the Android
 * settings.
 */
fun createAllChannels(context: Context) {
    AppNewContentNotifier.createChannels(context)
    AppDeviceSyncNotifier.createChannel(context)
    DownloadChannel.create(context)
    LibraryScanWorker.createChannel(context)
    if (WatchTransferWorker.isUsed) {
        WatchTransferWorker.createChannel(context)
    } else {
        NotificationManagerCompat.from(context).deleteNotificationChannel(WatchTransferWorker.CHANNEL_ID)
    }
}
