package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether the device has mobile data at all (a modem). Without one (most tablets), a metered network is a phone's hotspot or a
 * Wi-Fi marked as metered: there the settings for mobile data are hidden and metered networks count as Wi-Fi, so downloads and
 * refreshes run, nothing is asked before streaming and streams stay original (user, 2026-12-04, concept 7.4). The stored values
 * stay untouched: a backup made here keeps them for a phone, and one restored here changes nothing.
 */
fun Context.hasMobileData(): Boolean = packageManager.hasSystemFeature(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) PackageManager.FEATURE_TELEPHONY_DATA else PackageManager.FEATURE_TELEPHONY,
)
