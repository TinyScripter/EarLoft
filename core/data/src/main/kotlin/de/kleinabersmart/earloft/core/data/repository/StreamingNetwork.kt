package de.kleinabersmart.earloft.core.data.repository

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * How streaming judges a metered network ([MobileStreaming]). Without a binding a metered network only counts as mobile data on a
 * device with a modem ([hasMobileData]); elsewhere it is a hotspot and counts as Wi-Fi. The car (concept 18.8, decision A5) has
 * its own data connection without the telephony feature: it binds [CAR], so streams follow the quality for mobile data there.
 * Background work isn't affected: it keeps treating the car's connection as Wi-Fi ([wifiWorkNetwork]).
 */
data class StreamingNetwork(
    /** A metered network counts as mobile data even without a modem. */
    val meteredIsMobile: Boolean,
) {
    companion object {
        val CAR = StreamingNetwork(meteredIsMobile = true)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface OptionalStreamingNetworkModule {
    @BindsOptionalOf
    fun network(): StreamingNetwork
}
