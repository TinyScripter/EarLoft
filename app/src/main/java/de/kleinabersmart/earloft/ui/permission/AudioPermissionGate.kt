package de.kleinabersmart.earloft.ui.permission

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.datasource.local.AudioPermission
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkPermissionPrompt
import de.kleinabersmart.earloft.core.ui.permission.LocalNetworkPermission
import de.kleinabersmart.earloft.core.ui.permission.findActivity
import de.kleinabersmart.earloft.core.ui.permission.openAppSettings
import de.kleinabersmart.earloft.core.ui.permission.isPermanentlyDeniedAfterRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State

/**
 * Shows [content] only once music may be read. [onGranted] is called on every change
 * to "granted" – also when the permission was granted in the system settings.
 * [onSkip]: continue without local music (disables it in the settings). With [enabled] `false`
 * (local music off) [content] always appears – in the same place, so navigation and state
 * are kept when toggling.
 */
@Composable
fun AudioPermissionGate(
    enabled: Boolean,
    onGranted: () -> Unit,
    onSkip: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(AudioPermission.isGranted(context)) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }
    val request = remember { RequestState() }

    // Only the permission the rationale explains (Play policy: ask in context): notifications have their own page in the setup
    // wizard, the home network is asked for by the server forms and [HomeNetworkPermissionPrompt] once a server at home exists.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { audioGranted ->
        requested = true
        granted = audioGranted
        // The system shows no dialog anymore only if it answered at once, as in [rememberPermissionRequester]: a dialog closed
        // with Back or beside it also leaves the rationale flag `false` (review2 J63).
        val rationaleAfter = context.findActivity()?.shouldShowRequestPermissionRationale(AudioPermission.name)
        val elapsedMs = SystemClock.elapsedRealtime() - request.launchedAt
        permanentlyDenied = isPermanentlyDeniedAfterRequest(audioGranted, request.rationaleBefore, rationaleAfter, elapsedMs)
    }

    LifecycleResumeEffect(Unit) {
        granted = AudioPermission.isGranted(context)
        onPauseOrDispose { }
    }

    // Record the home-network state before it can be granted in the app settings opened from here (review5 P41).
    LaunchedEffect(Unit) { LocalNetworkPermission.isGranted(context) }

    // Only on change: otherwise every new activity (rotation, light/dark, language) would run a full music scan.
    var wasGranted by rememberSaveable { mutableStateOf(granted) }
    LaunchedEffect(granted) {
        if (granted && !wasGranted) onGranted()
        wasGranted = granted
    }

    if (granted || !enabled) {
        content()
    } else {
        PermissionRationale(
            permanentlyDenied = requested && permanentlyDenied,
            onRequest = {
                request.rationaleBefore = context.findActivity()?.shouldShowRequestPermissionRationale(AudioPermission.name) == true
                request.launchedAt = SystemClock.elapsedRealtime()
                launcher.launch(AudioPermission.name)
            },
            onOpenSettings = { context.openAppSettings() },
            onSkip = onSkip,
        )
    }
}

/** Asks for a permission when invoked. [denied]: the last answer was a refusal, for a sentence next to what needs the permission. */
@Stable
class PermissionRequester internal constructor(denied: State<Boolean>, private val ask: () -> Unit) : () -> Unit {
    val denied: Boolean by denied

    override fun invoke() = ask()
}

/**
 * Requests the music permission outside the gate (e.g. when enabling local music).
 * [onResult] receives `true` if it is granted. If the system no longer shows a dialog, one of the app
 * explains that and leads to its page in the system settings.
 */
@Composable
fun rememberAudioPermissionRequester(onResult: (granted: Boolean) -> Unit): PermissionRequester {
    val context = LocalContext.current
    return rememberPermissionRequester(
        permission = AudioPermission.name,
        deniedTitle = R.string.permission_audio_title,
        deniedText = R.string.permission_denied_text,
        isGranted = { AudioPermission.isGranted(context) },
        onResult = onResult,
    )
}

/** Why a switch for files on this device stayed off: shown in its row after the permission was refused. */
@Composable
fun PermissionRequester.audioProblem(): String? = if (denied) stringResource(R.string.permission_audio_needed) else null

/**
 * Requests [permission]; if the system shows no dialog any more (permanently denied), a dialog with [deniedTitle] and [deniedText]
 * offers the app's page in the system settings: opening it unasked looked as if the app had thrown the user out. That is the case only if the rationale flag was `false` before and after and the answer came at once: a
 * dialog closed with Back or by tapping beside it, and a second, deliberate "Don't allow", also end with `false` and
 * must not jump to the settings (review G21). Granted there, [onResult] follows with `true` on the return to the app; otherwise
 * the switch that asked stayed off and needed a second tap (review4 T32).
 */
@Composable
internal fun rememberPermissionRequester(
    permission: String,
    @StringRes deniedTitle: Int,
    @StringRes deniedText: Int,
    isGranted: () -> Boolean,
    onResult: (granted: Boolean) -> Unit,
): PermissionRequester {
    val context = LocalContext.current
    val request = remember { RequestState() }
    // Saved: the activity may be created anew while the user is in the system settings (dark mode, font size); the grant there
    // would then no longer count (review5 P42).
    var inSettings by rememberSaveable { mutableStateOf(false) }
    var offersSettings by rememberSaveable { mutableStateOf(false) }
    val denied = rememberSaveable { mutableStateOf(false) }
    val currentOnResult by rememberUpdatedState(onResult)
    val currentIsGranted by rememberUpdatedState(isGranted)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val rationaleAfter = context.findActivity()?.shouldShowRequestPermissionRationale(permission)
        val elapsedMs = SystemClock.elapsedRealtime() - request.launchedAt
        if (isPermanentlyDeniedAfterRequest(granted, request.rationaleBefore, rationaleAfter, elapsedMs)) {
            offersSettings = true
        }
        denied.value = !granted
        onResult(granted)
    }
    LifecycleResumeEffect(Unit) {
        if (currentIsGranted()) {
            denied.value = false
            if (inSettings) {
                inSettings = false
                currentOnResult(true)
            }
        }
        onPauseOrDispose { }
    }
    if (offersSettings) {
        AlertDialog(
            onDismissRequest = { offersSettings = false },
            title = { Text(stringResource(deniedTitle)) },
            text = { Text(stringResource(deniedText)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        offersSettings = false
                        inSettings = true
                        context.openAppSettings()
                    },
                ) { Text(stringResource(UiR.string.permission_open_settings)) }
            },
            dismissButton = { TextButton(onClick = { offersSettings = false }) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
    return PermissionRequester(denied) {
        if (isGranted()) {
            denied.value = false
            onResult(true)
        } else {
            request.rationaleBefore = context.findActivity()?.shouldShowRequestPermissionRationale(permission) == true
            request.launchedAt = SystemClock.elapsedRealtime()
            launcher.launch(permission)
        }
    }
}

private class RequestState {
    var rationaleBefore = false
    var launchedAt = 0L
}

@Composable
private fun PermissionRationale(
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) = Surface(modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(DesignR.drawable.ic_music_note),
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.permission_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(if (permanentlyDenied) R.string.permission_denied_text else R.string.permission_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        if (permanentlyDenied) {
            Button(onClick = onOpenSettings) { Text(stringResource(UiR.string.permission_open_settings)) }
        } else {
            Button(onClick = onRequest) { Text(stringResource(R.string.permission_grant)) }
        }
        TextButton(onClick = onSkip, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.permission_skip))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PermissionRationalePreview() {
    EarLoftTheme {
        PermissionRationale(permanentlyDenied = false, onRequest = {}, onOpenSettings = {}, onSkip = {})
    }
}
