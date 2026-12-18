package de.kleinabersmart.earloft.core.data.devicesync

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * When the device sync runs besides the occasions every device has ([DeviceSync]). Without a binding [PHONE] applies. The car
 * (concept 18.5) only runs while it is driven and may be switched off right after a pause: it binds [CAR].
 */
data class SyncTiming(
    /** How long after a pause or stop the state goes out. */
    val pauseDelaySeconds: Long,
    /**
     * Pull as soon as a media system connects to the playback service and before playback resumes ([DeviceSync.pullForPlayback]),
     * so that it goes on where another device stopped.
     */
    val pullForPlayback: Boolean,
    /**
     * Leave one more run for the time after the device was switched off: Android Automotive runs jobs that need an idle device in
     * its Garage Mode, with network. A change made just before switching off goes out then if the network didn't let it out before.
     */
    val idleRun: Boolean,
) {
    companion object {
        val PHONE = SyncTiming(pauseDelaySeconds = DeviceSync.SOON_DELAY_S, pullForPlayback = false, idleRun = false)
        val CAR = SyncTiming(pauseDelaySeconds = 0, pullForPlayback = true, idleRun = true)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface OptionalSyncTimingModule {
    @BindsOptionalOf
    fun timing(): SyncTiming
}
