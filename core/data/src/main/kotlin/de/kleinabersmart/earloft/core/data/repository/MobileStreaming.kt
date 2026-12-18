package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.net.ConnectivityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import kotlinx.coroutines.flow.first
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** Whether streaming is currently over a metered network (mobile data) and at which quality (concept 7.4). */
@Singleton
open class MobileStreaming @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val librarySettings: LibrarySettings,
    network: Optional<StreamingNetwork> = Optional.empty(),
) {
    private val meteredIsMobile = network.map { it.meteredIsMobile }.orElse(false)

    /**
     * Metered or no network. `false` on Wi-Fi, and on a device without mobile data ([hasMobileData]): there a metered network
     * is a hotspot and counts as Wi-Fi (streams stay original, preloading as on Wi-Fi), unless [StreamingNetwork] says otherwise.
     */
    open fun isMetered(): Boolean =
        (meteredIsMobile || context.hasMobileData()) &&
            (context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true)

    /** Format and maximum bitrate (kbit/s) the server should currently transcode streams to; `null` for original. */
    open suspend fun transcodeTo(): Pair<String, Int>? =
        if (isMetered()) librarySettings.mobileStreamQuality.first().transcodeTo else null
}
