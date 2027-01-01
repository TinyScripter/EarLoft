package de.kleinabersmart.earloft.core.ui.devicesync

import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.IconButton
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.listSaver
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import de.kleinabersmart.earloft.core.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.data.devicesync.ChannelStatus
import de.kleinabersmart.earloft.core.data.devicesync.GpodderAccount
import de.kleinabersmart.earloft.core.data.devicesync.GpodderConnection
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkBlockedHint
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkError
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.PasswordField
import de.kleinabersmart.earloft.core.ui.permission.blockedByHomeNetwork
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.pageBarHeight
import de.kleinabersmart.earloft.core.ui.components.rememberDiscardGuard
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkRequester
import de.kleinabersmart.earloft.core.ui.permission.rememberLocalNetworkGranted
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.settings.relativeAge
import de.kleinabersmart.earloft.core.ui.settings.MINUTE_MS
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.components.UsernameField
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkRequestHint

/** Settings → Sync and backup → Sync between devices (`sync_konzept.md` 6). */
@Composable
fun DeviceSyncScreen(
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
    /** The phone: hands its servers to the car over Drive (concept 18.4a); the car itself passes nothing. */
    onPairCar: (() -> Unit)? = null,
    viewModel: DeviceSyncViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val drive by viewModel.drive.collectAsStateWithLifecycle()
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    var adopting by rememberSaveable { mutableStateOf(false) }
    var confirmDriveOff by rememberSaveable { mutableStateOf(false) }
    var confirmDriveDelete by rememberSaveable { mutableStateOf(false) }
    var removingDevice by rememberSaveable { mutableStateOf<String?>(null) }
    val account = state.account
    val homeNetworkGranted = rememberLocalNetworkGranted()
    LaunchedEffect(account != null) { if (account != null) viewModel.checkOtherDevices() }
    LaunchedEffect(drive.enabled) { if (drive.enabled) viewModel.loadDriveDevices() }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onDriveConsent(result.data)
    }
    // The account choice and consent of Google, if it needs them; otherwise it turns on right away.
    LaunchedEffect(viewModel) {
        viewModel.driveConsentRequests.collect { consent.launch(IntentSenderRequest.Builder(it).build()) }
    }
    val askDrive: () -> Unit = viewModel::requestDrive

    SettingsPage(stringResource(R.string.settings_device_sync), onBack, modifier) {
        item(key = "intro") {
            Text(
                stringResource(R.string.device_sync_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
        if (!state.loaded) return@SettingsPage
        // Times decide which change is newer; with a clock far off, a change made here may lose against an older one.
        if (state.clockFarOff && (account != null || drive.enabled)) {
            item(key = "clock-off") {
                Text(
                    stringResource(R.string.device_sync_clock_off),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
        }
        if (state.loginNeededFeeds > 0) {
            item(key = "login-needed") {
                Text(
                    pluralStringResource(R.plurals.device_sync_login_needed, state.loginNeededFeeds, state.loginNeededFeeds),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
        }
        group("drive", { stringResource(R.string.device_sync_drive_title) }) {
            if (!drive.enabled) {
                row("drive-on") {
                    ClickRow(
                        title = stringResource(R.string.device_sync_drive_enable),
                        value = stringResource(R.string.device_sync_drive_enable_summary),
                        icon = DesignR.drawable.ic_cloud,
                        onClick = askDrive,
                    )
                }
                return@group
            }
            drive.account?.let { email ->
                row("drive-account") {
                    ListItem(
                        headlineContent = { Text(email) },
                        leadingContent = { Icon(painterResource(DesignR.drawable.ic_person), contentDescription = null) },
                    )
                }
            }
            row("drive-status") {
                val needsConsent = drive.status?.authRejected == true
                ListItem(
                    headlineContent = { Text(stringResource(R.string.device_sync_now)) },
                    supportingContent = {
                        Text(if (needsConsent) stringResource(R.string.device_sync_drive_auth_needed) else statusText(drive.status, state.syncing))
                    },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_cloud_sync), contentDescription = null) },
                    modifier = Modifier.clickable(enabled = !state.syncing, onClick = if (needsConsent) askDrive else viewModel::syncNow),
                )
            }
            drive.devices.orEmpty().forEach { device ->
                row("drive-device-${device.fileId}") {
                    ListItem(
                        headlineContent = { Text(device.name) },
                        supportingContent = {
                            Text(
                                if (device.isThis) {
                                    stringResource(R.string.device_sync_drive_this_device)
                                } else {
                                    stringResource(R.string.device_sync_drive_written, relativeAge(System.currentTimeMillis() - device.writtenAt))
                                },
                            )
                        },
                        leadingContent = { Icon(painterResource(DesignR.drawable.ic_cloud), contentDescription = null) },
                        trailingContent = if (device.isThis) {
                            null
                        } else {
                            {
                                IconButton(onClick = { removingDevice = device.fileId }) {
                                    Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.device_sync_drive_remove_device))
                                }
                            }
                        },
                    )
                }
            }
            if (onPairCar != null) {
                row("drive-pair-car") {
                    ClickRow(
                        title = stringResource(R.string.pairing_phone_title),
                        value = stringResource(R.string.pairing_phone_summary),
                        icon = DesignR.drawable.ic_car,
                        onClick = onPairCar,
                    )
                }
            }
            row("drive-off") {
                ClickRow(
                    title = stringResource(R.string.device_sync_drive_off),
                    value = stringResource(R.string.device_sync_drive_off_summary),
                    icon = DesignR.drawable.ic_sync_disabled,
                    onClick = { confirmDriveOff = true },
                )
            }
            row("drive-delete") {
                ClickRow(
                    title = stringResource(R.string.device_sync_drive_delete_all),
                    value = stringResource(R.string.device_sync_drive_delete_all_summary),
                    icon = DesignR.drawable.ic_delete,
                    onClick = { confirmDriveDelete = true },
                )
            }
        }
        group("gpodder", { "gpodder" }) {
            if (account == null) {
                row("connect") {
                    ClickRow(
                        title = stringResource(R.string.device_sync_connect),
                        value = stringResource(R.string.device_sync_connect_summary),
                        icon = DesignR.drawable.ic_add,
                        onClick = onConnect,
                    )
                }
                return@group
            }
            row("account") {
                val host = account.baseUrl.toHttpUrlOrNull()?.host ?: account.baseUrl
                ListItem(
                    headlineContent = { Text(stringResource(R.string.device_sync_account, account.username, host)) },
                    supportingContent = { Text(stringResource(R.string.device_sync_device, viewModel.deviceCaption)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_cloud), contentDescription = null) },
                )
            }
            row("status") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.device_sync_now)) },
                    // A rejected password has its own row below ("Sign in again"); here only when the last attempt failed.
                    supportingContent = { Text(statusText(state.status, state.syncing, rejectionShownElsewhere = true)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_cloud_sync), contentDescription = null) },
                    modifier = Modifier.clickable(enabled = !state.syncing, onClick = viewModel::syncNow),
                )
            }
            // The server rejected the password (changed, app password revoked): enter the new one, the rest stays (review6 X33).
            if (state.status?.authRejected == true) {
                row("sign-in-again") {
                    ClickRow(
                        title = stringResource(R.string.device_sync_sign_in_again),
                        value = stringResource(R.string.device_sync_error_credentials),
                        icon = DesignR.drawable.ic_person,
                        onClick = onReconnect,
                    )
                }
            }
            // Without the permission every run at a server on the home network ends in a timeout (review6 X14).
            if (blockedByHomeNetwork(state.status?.unreachable == true, account.baseUrl, homeNetworkGranted)) {
                row("home-network") { HomeNetworkBlockedHint(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
            if (state.otherFeedCount > 0) {
                row("adopt") {
                    ClickRow(
                        title = stringResource(R.string.device_sync_adopt),
                        value = pluralStringResource(R.plurals.device_sync_adopt_summary, state.otherFeedCount, state.otherFeedCount),
                        icon = DesignR.drawable.ic_podcasts,
                        onClick = { adopting = true },
                    )
                }
            }
            row("disconnect") {
                ClickRow(
                    title = stringResource(R.string.device_sync_disconnect),
                    value = stringResource(R.string.device_sync_disconnect_summary),
                    icon = DesignR.drawable.ic_sync_disabled,
                    onClick = { confirmDisconnect = true },
                )
            }
        }
        item(key = "gpodder-hint") {
            Text(
                stringResource(R.string.device_sync_gpodder_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
    }

    val removing = drive.devices.orEmpty().firstOrNull { it.fileId == removingDevice }
    if (removing != null) {
        AlertDialog(
            onDismissRequest = { removingDevice = null },
            text = { Text(stringResource(R.string.device_sync_drive_remove_device_confirm, removing.name)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    removingDevice = null
                    viewModel.removeDriveDevice(removing)
                }) { Text(stringResource(R.string.action_remove)) }
            },
            dismissButton = { TextButton(onClick = { removingDevice = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    if (confirmDriveOff) {
        AlertDialog(
            onDismissRequest = { confirmDriveOff = false },
            title = { Text(stringResource(R.string.device_sync_drive_off)) },
            text = { Text(stringResource(R.string.device_sync_drive_off_confirm)) },
            // Three choices; stacked, since the labels are long in some languages. Cancel leaves everything as it is.
            confirmButton = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    DestructiveTextButton(onClick = {
                        confirmDriveOff = false
                        viewModel.disableDrive(deleteOwnFile = true)
                    }) { Text(stringResource(R.string.device_sync_drive_off_delete)) }
                    TextButton(onClick = {
                        confirmDriveOff = false
                        viewModel.disableDrive(deleteOwnFile = false)
                    }) { Text(stringResource(R.string.device_sync_drive_off_keep)) }
                    TextButton(onClick = { confirmDriveOff = false }) { Text(stringResource(android.R.string.cancel)) }
                }
            },
        )
    }

    if (confirmDriveDelete) {
        AlertDialog(
            onDismissRequest = { confirmDriveDelete = false },
            text = { Text(stringResource(R.string.device_sync_drive_delete_all_confirm)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    confirmDriveDelete = false
                    viewModel.deleteDriveData()
                }) { Text(stringResource(R.string.device_sync_drive_delete_action)) }
            },
            dismissButton = { TextButton(onClick = { confirmDriveDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    if (confirmDisconnect && account != null) {
        val host = account.baseUrl.toHttpUrlOrNull()?.host ?: account.baseUrl
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            text = { Text(stringResource(R.string.device_sync_disconnect_confirm, host)) },
            confirmButton = {
                DestructiveTextButton(
                    onClick = {
                        confirmDisconnect = false
                        viewModel.disconnect()
                    },
                ) { Text(stringResource(R.string.device_sync_disconnect)) }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    val others = state.otherFeeds
    if (adopting && others != null) {
        val all = remember(others) { others.flatMap { it.urls }.distinct() }
        // Saved: turning the screen keeps the choice.
        var chosen by rememberSaveable(
            others,
            saver = listSaver<MutableState<Set<String>>, String>(save = { it.value.toList() }, restore = { mutableStateOf(it.toSet()) }),
        ) { mutableStateOf(all.toSet()) }
        AlertDialog(
            onDismissRequest = { adopting = false },
            title = { Text(stringResource(R.string.device_sync_adopt)) },
            text = {
                LazyColumn {
                    others.forEach { device ->
                        item(key = "device-${device.deviceId}") {
                            Text(device.caption, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        }
                        items(device.urls, key = { "${device.deviceId}-$it" }) { url ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = minTouchSize())
                                    .toggleable(value = url in chosen, role = Role.Checkbox) { on -> chosen = if (on) chosen + url else chosen - url },
                            ) {
                                Checkbox(checked = url in chosen, onCheckedChange = null)
                                val title = device.titles[url]
                                Column(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp)) {
                                    if (title != null) Text(title, style = MaterialTheme.typography.bodyMedium)
                                    // The host tells apart two podcasts of the same name; without a title the address is all there is.
                                    Text(
                                        if (title != null) url.toHttpUrlOrNull()?.host ?: url.substringAfter("://") else url.substringAfter("://"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = chosen.isNotEmpty(),
                    onClick = {
                        adopting = false
                        viewModel.adopt(chosen)
                    },
                ) { Text(stringResource(R.string.device_sync_adopt_action)) }
            },
            dismissButton = { TextButton(onClick = { adopting = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun statusText(status: ChannelStatus?, syncing: Boolean, rejectionShownElsewhere: Boolean = false): String {
    val now = System.currentTimeMillis()
    return when {
        syncing -> stringResource(R.string.device_sync_running)
        status == null || (status.lastSuccessAt == 0L && !status.failing) -> stringResource(R.string.device_sync_never)
        status.authRejected && !rejectionShownElsewhere -> stringResource(R.string.device_sync_error_credentials)
        status.failing -> stringResource(R.string.device_sync_failed, relativeAge(now - status.lastErrorAt))
        now - status.lastSuccessAt < MINUTE_MS -> stringResource(R.string.server_synced_just_now)
        else -> stringResource(R.string.server_last_sync, relativeAge(now - status.lastSuccessAt))
    }
}

/**
 * The form for connecting a gpodder or Nextcloud account. [reconnect]: the server rejected the password of the connected account;
 * kind, address and user name are those of the account and stay as they are, only the new password is asked for (review6 X33).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GpodderConnectScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    reconnect: Boolean = false,
    viewModel: DeviceSyncViewModel = hiltViewModel(),
) {
    val connectState by viewModel.connectState.collectAsStateWithLifecycle()
    val connected by viewModel.state.collectAsStateWithLifecycle()
    val account = connected.account.takeIf { reconnect }
    var typedKind by rememberSaveable { mutableStateOf(GpodderKind.GPODDER_NET) }
    var typedAddress by rememberSaveable { mutableStateOf("") }
    var typedUsername by rememberSaveable { mutableStateOf("") }
    val kind = account?.kind ?: typedKind
    val address = account?.baseUrl ?: typedAddress
    val username = account?.username ?: typedUsername
    // Not saveable: the saved instance state is a plain bundle (review6 X30).
    val password = viewModel.connectPassword
    var allowHttp by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connectState) {
        if (connectState == GpodderConnectState.Connected) {
            viewModel.resetConnect()
            onDone()
        }
    }
    // An error goes when the user changes something, not when the screen is built anew (turning it, review6 X31).
    LaunchedEffect(viewModel) {
        snapshotFlow { listOf(typedKind, typedAddress, typedUsername, viewModel.connectPassword) }.drop(1).collect { viewModel.clearConnectFailure() }
    }
    val dirty = password.isNotEmpty() || (!reconnect && (typedAddress.isNotBlank() || typedUsername.isNotBlank()))
    val close = rememberDiscardGuard(dirty = dirty && connectState != GpodderConnectState.Connecting, onClose = onBack)

    val isHttp = kind != GpodderKind.GPODDER_NET && address.trim().startsWith("http://", ignoreCase = true)
    val connecting = connectState == GpodderConnectState.Connecting
    val canConnect = !connecting && (!reconnect || account != null) && username.isNotBlank() && password.isNotEmpty() &&
        (kind == GpodderKind.GPODDER_NET || address.isNotBlank()) && (!isHttp || allowHttp || reconnect)
    // gpodder.net is on the internet; the other kinds may be a server at home, which needs the permission from Android 17 on.
    val homeAddress = if (kind == GpodderKind.GPODDER_NET) "" else address
    val askAndConnect = rememberHomeNetworkRequester { viewModel.connect(kind, address, username, password, reconnect) }
    val connect = { if (canConnect) askAndConnect(homeAddress) }

    Column(modifier.fillMaxSize().readableWidth(LocalPageMaxWidth.current).imePadding()) {
        TopAppBar(
            title = { Text(stringResource(if (reconnect) R.string.device_sync_sign_in_again else R.string.device_sync_connect)) },
            navigationIcon = { BackButton(close) },
            expandedHeight = pageBarHeight(),
        )
        if (connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp)) {
            Column(Modifier.selectableGroup()) {
                GpodderKind.entries.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = minTouchSize())
                            .selectable(selected = kind == option, enabled = !reconnect, role = Role.RadioButton, onClick = { typedKind = option }),
                    ) {
                        RadioButton(selected = kind == option, onClick = null, enabled = !reconnect)
                        Text(stringResource(option.label), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (kind == GpodderKind.GPODDER_NET) {
                Text(
                    stringResource(R.string.device_sync_gpodder_net_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                OutlinedTextField(
                    value = address,
                    onValueChange = { typedAddress = it },
                    enabled = !reconnect,
                    label = { Text(stringResource(R.string.device_sync_address)) },
                    placeholder = { Text(if (kind.dialect == GpodderDialect.NEXTCLOUD) "https://cloud.example.org" else "https://sync.example.org") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            UsernameField(
                value = username,
                onValueChange = { typedUsername = it },
                enabled = !reconnect,
                label = stringResource(R.string.device_sync_username),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            PasswordField(
                value = password,
                onValueChange = viewModel::onConnectPasswordChange,
                label = stringResource(if (kind == GpodderKind.NEXTCLOUD) R.string.device_sync_app_password else R.string.device_sync_password),
                imeAction = ImeAction.Done,
                onDone = { connect() },
                supportingText = if (kind == GpodderKind.NEXTCLOUD) {
                    { Text(stringResource(R.string.device_sync_app_password_summary)) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (isHttp) {
                Text(
                    stringResource(R.string.device_sync_http_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Signing in again keeps the address that was confirmed when connecting: nothing to tick a second time.
            if (isHttp && !reconnect) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minTouchSize())
                        .toggleable(value = allowHttp, role = Role.Checkbox, onValueChange = { allowHttp = it }),
                ) {
                    Checkbox(checked = allowHttp, onCheckedChange = null)
                    Text(stringResource(R.string.add_server_allow_http), modifier = Modifier.padding(start = 8.dp))
                }
            }
            HomeNetworkRequestHint(homeAddress, Modifier.padding(top = 8.dp))
            (connectState as? GpodderConnectState.Failed)?.let {
                when (rememberHomeNetworkError(it, it.message == R.string.device_sync_error_unreachable, homeAddress)) {
                    HomeNetworkError.BLOCKED -> HomeNetworkBlockedHint(Modifier.padding(top = 8.dp))
                    HomeNetworkError.GRANTED_SINCE -> Unit
                    HomeNetworkError.NONE -> Text(
                        stringResource(it.message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            Button(onClick = connect, enabled = canConnect, modifier = Modifier.padding(top = 16.dp).align(Alignment.End)) {
                Text(stringResource(R.string.device_sync_connect_action))
            }
        }
    }
}

/** The kind of server that the connected [GpodderAccount] was made with. */
private val GpodderAccount.kind: GpodderKind
    get() = when {
        dialect == GpodderDialect.NEXTCLOUD -> GpodderKind.NEXTCLOUD
        baseUrl == GpodderConnection.GPODDER_NET -> GpodderKind.GPODDER_NET
        else -> GpodderKind.GPODDER
    }

private val GpodderKind.label: Int
    get() = when (this) {
        GpodderKind.GPODDER_NET -> R.string.device_sync_kind_gpodder_net
        GpodderKind.GPODDER -> R.string.device_sync_kind_gpodder
        GpodderKind.NEXTCLOUD -> R.string.device_sync_kind_nextcloud
    }
