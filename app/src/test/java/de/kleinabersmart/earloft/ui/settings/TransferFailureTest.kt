package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.net.Uri
import de.kleinabersmart.earloft.testing.awaitReal
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

/**
 * A file whose permission was taken back: the content resolver throws a `SecurityException` on reading and writing, which is no
 * `IOException` (review5 P44).
 */
internal fun revokedFile(context: Context): Uri {
    val uri = Uri.parse("content://de.example.files/document/revoked")
    val resolver = shadowOf(context.contentResolver)
    resolver.registerInputStreamSupplier(uri) { throw SecurityException("Permission Denial") }
    resolver.registerOutputStreamSupplier(uri) { throw SecurityException("Permission Denial") }
    return uri
}

/** Runs [action] and waits until a snackbar with [text] is shown. */
internal suspend fun TestScope.awaitSnackbar(snackbars: Snackbars, text: String, action: () -> Unit) {
    val shown = CopyOnWriteArrayList<String>()
    backgroundScope.launch(Dispatchers.Unconfined) { snackbars.messages.collect { shown += it.text } }
    action()
    awaitReal { while (text !in shown) delay(10.milliseconds) }
}
