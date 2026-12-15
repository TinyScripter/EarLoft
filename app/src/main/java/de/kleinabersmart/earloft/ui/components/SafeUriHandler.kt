package de.kleinabersmart.earloft.ui.components

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.platform.UriHandler
import androidx.core.net.toUri

/**
 * Opens links of the app's texts (show notes, book descriptions, About, privacy policy) and link buttons without ever crashing.
 * Compose's own handler only turns a missing app into an `IllegalArgumentException`, which the text catches; a link from a feed or
 * server can fail in other ways, e.g. `file:///C:/…` from show notes copied out of a local document (`FileUriExposedException`,
 * review9 R9-2) or a target that needs a permission (`SecurityException`). Such a link does nothing, like one without a matching app.
 * Provided once for the whole UI in `MainActivity`; dialogs and sheets inherit it.
 */
class SafeUriHandler(
    private val start: (Intent) -> Unit,
) : UriHandler {

    constructor(context: Context) : this({ intent -> context.startActivity(intent) })

    override fun openUri(uri: String) {
        try {
            start(Intent(Intent.ACTION_VIEW, uri.toUri()))
        } catch (e: RuntimeException) {
            // ActivityNotFoundException, FileUriExposedException, SecurityException: the link stays without effect.
            // Only the scheme: the address may carry a token, and one without a scheme would otherwise be logged whole.
            Log.w(TAG, "Link not opened (${uri.substringBefore(':', missingDelimiterValue = "no scheme")}): ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "SafeUriHandler"
    }
}
