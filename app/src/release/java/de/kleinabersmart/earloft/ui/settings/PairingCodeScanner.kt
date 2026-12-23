package de.kleinabersmart.earloft.ui.settings

import android.content.Context

/**
 * Release builds have no car pairing yet and so no code scanner: Google's library (ML Kit) would initialize at every app start and
 * belong into Play's data safety form. The debug source set has the real one.
 */
@Suppress("UNUSED_PARAMETER")
internal fun scanPairingCode(context: Context, onScanned: (String?) -> Unit, onUnavailable: () -> Unit) = onUnavailable()
