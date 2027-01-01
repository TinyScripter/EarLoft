package de.kleinabersmart.earloft.ui.permission

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import de.kleinabersmart.earloft.R

/** The app's notices (new content, downloads) need a permission from Android 13 on; the playback notification doesn't. */
object NotificationPermission {
    val isRequired: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun isGranted(context: Context): Boolean = !isRequired ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

/**
 * Requests notifications (setup wizard, concept 15). [onResult] receives `true` if they are allowed.
 * If the system no longer shows a dialog, one of the app leads to its page in the system settings.
 * Below Android 13 [NotificationPermission.isGranted] is always `true`, so the permission is never requested there.
 */
@SuppressLint("InlinedApi")
@Composable
fun rememberNotificationPermissionRequester(onResult: (granted: Boolean) -> Unit): PermissionRequester {
    val context = LocalContext.current
    return rememberPermissionRequester(
        permission = Manifest.permission.POST_NOTIFICATIONS,
        deniedTitle = R.string.setup_notifications_title,
        deniedText = R.string.permission_notifications_denied_text,
        isGranted = { NotificationPermission.isGranted(context) },
        onResult = onResult,
    )
}
