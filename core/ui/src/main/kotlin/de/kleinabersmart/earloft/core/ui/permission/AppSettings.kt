package de.kleinabersmart.earloft.core.ui.permission

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.ui.components.startOrHint

/** The app's page in the system settings (permissions); a hint instead of a crash where there is none. */
fun Context.openAppSettings() = startOrHint(this) {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/**
 * The way to the home network permission once the system no longer asks (after two denials) – only from here, where the user
 * sees the sync error, not from the request at app start (review4 T5).
 */
@Composable
fun HomeNetworkSettingsButton() {
    val context = LocalContext.current
    // Its label in line with the status text above.
    TextButton(onClick = { context.openAppSettings() }, modifier = Modifier.offset(x = (-12).dp)) {
        Text(stringResource(R.string.permission_open_settings))
    }
}

/** The activity behind a Compose context, to ask it about permission rationales. */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Whether the system denied a permission request without showing a dialog: denied, no rationale before or after, and answered
 * faster than a person could ([NO_DIALOG_MS]; review2 J63).
 */
fun isPermanentlyDeniedAfterRequest(
    granted: Boolean,
    rationaleBefore: Boolean,
    rationaleAfter: Boolean?,
    elapsedMs: Long,
): Boolean = !granted && !rationaleBefore && rationaleAfter == false && elapsedMs < NO_DIALOG_MS

/** Without a dialog the system answers within a few frames; a person needs longer. */
const val NO_DIALOG_MS = 500L
