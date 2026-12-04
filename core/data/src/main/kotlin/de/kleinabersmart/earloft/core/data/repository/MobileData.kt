package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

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
