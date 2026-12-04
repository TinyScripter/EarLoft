package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.NetworkType

/**
 * Whether the device has mobile data at all (a modem). Without one (most tablets), a metered network is a phone's hotspot or a
 * Wi-Fi marked as metered: there the settings for mobile data are hidden and metered networks count as Wi-Fi, so downloads and
 * refreshes run, nothing is asked before streaming and streams stay original (user, 2026-12-04, concept 7.4). The stored values
 * stay untouched: a backup made here keeps them for a phone, and one restored here changes nothing.
 *
 * `FEATURE_TELEPHONY_DATA` or `FEATURE_TELEPHONY`: only devices launched with Android 13 or later must declare the telephony
 * subfeatures, a phone updated to 13 may lack it and would lose its mobile data settings (and download over mobile data without
 * asking). Tablets without a modem declare neither; a device with telephony but no data only shows the settings.
 */
fun Context.hasMobileData(): Boolean {
    val features = packageManager
    return (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && features.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA)) ||
        features.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
}

/**
 * The network for background work that waits for Wi-Fi (library syncs, automatic book downloads, offline images): unmetered, and
 * without a modem any connection, a hotspot counting as Wi-Fi there ([hasMobileData]; user, 2026-12-04).
 */
fun Context.wifiWorkNetwork(): NetworkType = if (hasMobileData()) NetworkType.UNMETERED else NetworkType.CONNECTED

/** Whether [capabilities] count as Wi-Fi: unmetered, or any network on a device without a modem ([wifiWorkNetwork]). */
fun Context.countsAsWifi(capabilities: NetworkCapabilities): Boolean =
    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || !hasMobileData()
