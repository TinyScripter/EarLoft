package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.util.Log
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Reads the car's pairing code (concept 18.4a) with the scanner of Google Play services: its own activity, no camera permission
 * for the app. Only in debug builds as long as car pairing is off in the release; see `carPairing` in `app/build.gradle.kts`.
 */
internal fun scanPairingCode(context: Context, onScanned: (String?) -> Unit, onUnavailable: () -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { onScanned(it.rawValue) }
        .addOnFailureListener { e ->
            // Closed by the user: nothing to say.
            if ((e as? MlKitException)?.errorCode != MlKitException.CODE_SCANNER_CANCELLED) {
                Log.w("PairCar", "Code scanner failed", e)
                onUnavailable()
            }
        }
}
