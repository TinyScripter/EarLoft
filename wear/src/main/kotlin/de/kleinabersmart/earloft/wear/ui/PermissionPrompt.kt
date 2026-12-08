package de.kleinabersmart.earloft.wear.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Text
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.download.LocalNetwork

private const val TAG = "PermissionPrompt"

/**
 * Notifications show running downloads in the drawer and as an icon on the watch face (Ongoing Activity, WO-V4). Exists from
 * API 33 on; below it counts as given ([isPermissionGranted]), so it is never asked there.
 */
internal const val NOTIFICATION_PERMISSION = "android.permission.POST_NOTIFICATIONS"

/**
 * The runtime permissions the start screen explains and asks for now (Core app quality `Runtime_Permissions`, W3): only once the
 * phone has set up the watch ([setUp]: something is selected for it, so downloads come), each only if needed, not yet given and
 * not explained before. The home network only if [homeNetworkNeeded] (a server at home or downloads already waiting for it).
 */
internal fun permissionsToExplain(
    setUp: Boolean,
    homeNetworkNeeded: Boolean,
    explained: Set<String>,
    granted: (String) -> Boolean,
): List<String> {
    if (!setUp) return emptyList()
    return buildList {
        if (homeNetworkNeeded) add(LocalNetwork.PERMISSION)
        add(NOTIFICATION_PERMISSION)
    }.filter { it !in explained && !granted(it) }
}

/** Whether [permission] is given; permissions that do not exist on this Android version count as given. */
internal fun isPermissionGranted(context: Context, permission: String): Boolean = when (permission) {
    LocalNetwork.PERMISSION -> LocalNetwork.isGranted(context)
    NOTIFICATION_PERMISSION -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    else -> ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * Explains [permissions] before the system asks (`Permission_Rationale`). "Allow" ([onAllow]) leads to the system dialogs,
 * "Not now" ([onLater]) leaves it at the hints on the start and storage screens.
 */
@Composable
internal fun PermissionExplainDialog(permissions: List<String>, onAllow: () -> Unit, onLater: () -> Unit) {
    val reasons = permissions.mapNotNull { permission ->
        when (permission) {
            LocalNetwork.PERMISSION -> R.string.permission_prompt_home_network
            NOTIFICATION_PERMISSION -> R.string.permission_prompt_notifications
            else -> null
        }
    }.map { stringResource(it) }
    AlertDialog(
        visible = permissions.isNotEmpty(),
        onDismissRequest = onLater,
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onAllow) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onLater) },
        title = { Text(stringResource(R.string.permission_prompt_title)) },
        text = { Text(reasons.joinToString("\n\n"), textAlign = TextAlign.Center) },
    )
}

/**
 * Asks for the home network permission; [onGranted] runs when it is given. If the system no longer shows a dialog (refused
 * twice), it opens the app's settings instead; coming back from there starts the downloads (`MainActivity.onResume`).
 */
@Composable
internal fun rememberHomeNetworkRequest(onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val currentOnGranted by rememberUpdatedState(onGranted)
    // Whether the system would have explained the request before it: after a refusal it would, after the second not any more.
    var rationaleBefore by remember { mutableStateOf(false) }
    // When the request went out (`elapsedRealtime`): an answer without a dialog comes at once.
    var requestedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val answeredAfterMs = SystemClock.elapsedRealtime() - requestedAt
        Log.d(TAG, "Home network permission answered after $answeredAfterMs ms, granted: $granted")
        when {
            granted -> currentOnGranted()
            // Refused twice: the system answers at once without a dialog, and the button did nothing. Only the settings of the
            // app are left (review6 XN13). Not after a dialog that was only swiped away: the rationale stays off then as well,
            // but the answer took the user's time (9.13).
            activity != null && !rationaleBefore && !activity.shouldShowRequestPermissionRationale(LocalNetwork.PERMISSION) &&
                answeredAfterMs < NO_DIALOG_MS ->
                openAppSettings(context)
        }
    }
    return {
        rationaleBefore = activity?.shouldShowRequestPermissionRationale(LocalNetwork.PERMISSION) == true
        requestedAt = SystemClock.elapsedRealtime()
        launcher.launch(LocalNetwork.PERMISSION)
    }
}

/** Below this the system answered without showing a dialog. */
private const val NO_DIALOG_MS = 1_000L

/** The settings of this app, where a permission the system no longer asks for can be given. */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No settings for the app", e)
    }
}
