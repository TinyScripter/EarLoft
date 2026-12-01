package de.kleinabersmart.earloft.core.data.devicesync

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Tells the user when a channel needs them (`sync_konzept.md` 4.1): Google wants the consent again, or a gpodder server rejects the
 * password. The background sync can't ask; the phone app shows a notification, the watch has none.
 */
interface DeviceSyncNotifier {
    /** [channelId] ([DriveChannel.ID], [GpodderChannel.ID]) stopped syncing until the user signs in again. */
    fun loginNeeded(channelId: String)

    /** [channelId] works again (or was turned off): the notice is no longer true. */
    fun loginFixed(channelId: String)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface OptionalDeviceSyncNotifierModule {
    @BindsOptionalOf
    fun notifier(): DeviceSyncNotifier
}
