package de.kleinabersmart.earloft.core.ui.settings

import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import de.kleinabersmart.earloft.core.ui.components.ListItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.text.KeyboardActions
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.core.net.toUri
import de.kleinabersmart.earloft.core.data.repository.PlexServerChoice
import de.kleinabersmart.earloft.core.ui.components.startOrHint
import de.kleinabersmart.earloft.core.ui.components.RemoveServerButton
import de.kleinabersmart.earloft.core.ui.components.PasswordField
import de.kleinabersmart.earloft.core.ui.components.rememberDiscardGuard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.pageBarHeight
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkBlockedHint
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberLocalNetworkRequester
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.autofill.ContentType
import de.kleinabersmart.earloft.core.ui.components.UsernameField
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkRequestHint
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkRequester

/**
 * Create ([sourceId] `null`) or edit a server. A new server that is set up already (same type, address and user) isn't
 * created twice: [onAlreadySetUp] opens the existing one, whose form then says so ([alreadySetUp], review H23).
 */
@Composable
fun ServerFormScreen(
    sourceId: String?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    alreadySetUp: Boolean = false,
    onAlreadySetUp: (sourceId: String) -> Unit = {},
    viewModel: ServerFormViewModel = hiltViewModel<ServerFormViewModel, ServerFormViewModel.Factory> { it.create(sourceId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) {
        if (state.done) onDone()
    }
    val existing = (state.result as? ConnectionResult.AlreadySetUp)?.sourceId
    LaunchedEffect(existing) {
        if (existing != null) onAlreadySetUp(existing)
    }
    // Only an address on the home network needs the permission. Via plex.tv there is no address yet, and the account's server is
    // usually one at home.
    val askAlways = rememberLocalNetworkRequester(viewModel::save)
    val askAtHome = rememberHomeNetworkRequester { viewModel.save() }
    ServerFormContent(
        state = state,
        alreadySetUp = alreadySetUp,
        onBack = onDone,
        onTypeChange = viewModel::onTypeChange,
        onBackToTypes = viewModel::backToTypeChoice,
        onNameChange = viewModel::onNameChange,
        onUrlChange = viewModel::onUrlChange,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onAllowHttpChange = viewModel::onAllowHttpChange,
        onAutoDownloadChange = viewModel::onAutoDownloadChange,
        onSave = { if (state.signsInViaPlex) askAlways() else askAtHome(state.url) },
        onRemove = viewModel::remove,
        onPlexSignIn = viewModel::startPlexSignIn,
        onPlexServerSelect = viewModel::onPlexServerSelect,
        onPlexManualChange = viewModel::onPlexManualChange,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerFormContent(
    state: ServerFormUiState,
    onBack: () -> Unit,
    onTypeChange: (SourceType) -> Unit,
    onNameChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onAllowHttpChange: (Boolean) -> Unit,
    onAutoDownloadChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: () -> Unit = {},
    alreadySetUp: Boolean = false,
    onPlexSignIn: () -> Unit = {},
    onPlexServerSelect: (String) -> Unit = {},
    onPlexManualChange: (Boolean) -> Unit = {},
    onBackToTypes: () -> Unit = {},
) {
    // A new server's form goes back to the list of types, not out of the screen.
    val backToTypes = !state.isEditing && state.typeChosen
    // Anything typed since the form opened is asked about before leaving (as in the Audiobookshelf form).
    val close = rememberDiscardGuard(dirty = state.isDirty, onClose = if (backToTypes) onBackToTypes else onBack)
    // Without input the guard lets Back through; it still only goes back one step.
    BackHandler(enabled = backToTypes && !state.isDirty, onBack = onBackToTypes)
    Column(modifier.fillMaxSize().readableWidth(LocalPageMaxWidth.current)) {
        TopAppBar(
            title = {
                Text(stringResource(if (state.isEditing) R.string.edit_server_title else R.string.add_server_title))
            },
            navigationIcon = { BackButton(close) },
            expandedHeight = pageBarHeight(),
        )
        if (state.isLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (state.choosesType) {
            ServerTypeList(onTypeChange, Modifier.weight(1f))
            return@Column
        }
        // On low windows, result and buttons stay pinned at the bottom, otherwise they'd be out of sight below the fields.
        val pinned = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 700.dp
        val actions: @Composable ColumnScope.() -> Unit = {
            state.result?.let { ResultText(it, state.type, state.url) }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                // "Connect" for a new server, "Save" for an existing one – the same words as in the Audiobookshelf form.
                Button(onClick = onSave, enabled = state.canSubmit) {
                    Text(stringResource(if (state.isEditing) R.string.add_server_save else R.string.spoken_abs_connect))
                }
                if (state.isBusy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        }
        Column(
            modifier = Modifier
                .then(if (pinned) Modifier.weight(1f) else Modifier.imePadding().navigationBarsPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (alreadySetUp) {
                Text(
                    stringResource(R.string.add_server_already_set_up),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            // The type is fixed after creation: songs, favorites and playlists depend on it. A new server names the type picked.
            if (!state.isEditing) {
                Text(stringResource(SERVER_TYPES.first { it.type == state.type }.name), style = MaterialTheme.typography.titleMedium)
            }
            if (state.signsInViaPlex) {
                PlexSignInSection(state.plex, onStart = onPlexSignIn, onSelect = onPlexServerSelect)
                TextButton(onClick = { onPlexManualChange(true) }, modifier = Modifier.offset(x = (-12).dp)) {
                    Text(stringResource(R.string.plex_manual))
                }
            } else {
                AddressAndLoginFields(state, onUrlChange, onUsernameChange, onPasswordChange)
                // When editing: a new token via plex.tv, e.g. after a restore.
                if (state.type == SourceType.PLEX) {
                    TextButton(onClick = { onPlexManualChange(false) }, modifier = Modifier.offset(x = (-12).dp)) {
                        Text(stringResource(R.string.plex_via_account))
                    }
                }
            }
            OutlinedTextField(
                value = state.name,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.add_server_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                // Enter on the last field submits, like the button.
                keyboardActions = KeyboardActions(onDone = { if (state.canSubmit) onSave() }),
                modifier = Modifier.fillMaxWidth(),
            )
            HttpConfirmation(state, onAllowHttpChange)
            if (!state.signsInViaPlex) HomeNetworkRequestHint(state.url)
            if (state.autoDownloadOffered) {
                // Like the checkbox above: the whole row toggles.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = state.autoDownload, role = Role.Switch, onValueChange = onAutoDownloadChange),
                ) {
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(stringResource(R.string.server_form_auto_download), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.server_form_auto_download_summary),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = state.autoDownload, onCheckedChange = null)
                }
            }

            if (!pinned) {
                actions()
                Spacer(Modifier.size(16.dp))
            }
            // Removing sits here, at the end of the form, instead of next to the switch in the list.
            if (state.isEditing) {
                RemoveServerButton(
                    title = stringResource(R.string.server_remove_title, state.name),
                    text = stringResource(R.string.server_remove_text),
                    onRemove = onRemove,
                )
                Spacer(Modifier.size(16.dp))
            }
        }
        if (pinned) {
            Column(
                Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = actions,
            )
        }
    }
}

/** Address, user name and password; for Plex no user name, and the token in place of the password. */
@Composable
private fun AddressAndLoginFields(
    state: ServerFormUiState,
    onUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
) {
    val isPlex = state.type == SourceType.PLEX
    val isWebDav = state.type == SourceType.WEBDAV
    OutlinedTextField(
        value = state.url,
        onValueChange = onUrlChange,
        label = { Text(stringResource(R.string.spoken_abs_url)) },
        supportingText = {
            when {
                isPlex -> AddressExample(stringResource(R.string.plex_url_hint))
                // A share is a folder, not a server: where to find its address (Nextcloud) and which password to use.
                isWebDav -> Column {
                    Text(stringResource(R.string.webdav_url_help))
                    AddressExample(stringResource(R.string.webdav_url_hint))
                }
                else -> AddressExample(stringResource(R.string.add_server_url_hint), "http://192.168.0.10:${state.type.usualPort}")
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    if (!isPlex) {
        UsernameField(
            value = state.username,
            onValueChange = onUsernameChange,
            label = stringResource(R.string.add_server_username),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    PasswordField(
        value = state.password,
        onValueChange = onPasswordChange,
        label = stringResource(if (isPlex) R.string.plex_token else R.string.add_server_password),
        imeAction = ImeAction.Next,
        supportingText = when {
            !state.isEditing -> null
            state.hasStoredPassword -> {
                { Text(stringResource(keepText(state.type))) }
            }
            else -> {
                { Text(stringResource(requiredText(state.type))) }
            }
        },
        contentType = if (isPlex) null else ContentType.Password,
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun keepText(type: SourceType): Int = when {
    type == SourceType.PLEX -> R.string.plex_token_keep
    type.signsIn -> R.string.edit_server_login_keep
    else -> R.string.edit_server_password_keep
}

private fun requiredText(type: SourceType): Int = when {
    type == SourceType.PLEX -> R.string.plex_token_required
    type.signsIn -> R.string.edit_server_login_required
    else -> R.string.edit_server_password_required
}

/** Below the text fields instead of below the address: the hint already appears while typing "http://" and would otherwise push the following fields away. */
@Composable
private fun HttpConfirmation(state: ServerFormUiState, onAllowHttpChange: (Boolean) -> Unit) {
    when {
        // The sign-in via plex.tv chooses the address itself; it only asks for an unencrypted one.
        state.signsInViaPlex -> {
            val url = state.plexHttpUrl ?: return
            Text(stringResource(R.string.plex_http_only, url), style = MaterialTheme.typography.bodyMedium)
        }
        !state.isHttp -> return
        state.onlyHttp -> Text(stringResource(R.string.add_server_http_only), style = MaterialTheme.typography.bodyMedium)
    }
    Text(
        // Basic auth sends the password itself with every request, not a token.
        stringResource(if (state.type == SourceType.WEBDAV) R.string.webdav_http_warning else R.string.add_server_http_warning),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    // The whole row toggles; the checkbox itself has no click and no name of its own.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // At least 48 dp tall, like every other row to tap.
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minTouchSize())
            .toggleable(value = state.allowHttp, role = Role.Checkbox, onValueChange = onAllowHttpChange),
    ) {
        Checkbox(checked = state.allowHttp, onCheckedChange = null)
        Text(stringResource(R.string.add_server_allow_http), modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * Sign-in via plex.tv (concept 16): a code that the user confirms on the Plex page (opened once per code) or types in at
 * plex.tv/link on another device; then the account's servers to choose from.
 */
@Composable
private fun PlexSignInSection(plex: PlexSignInUi?, onStart: () -> Unit, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val openPage: (String) -> Unit = { url -> startOrHint(context) { CustomTabsIntent.Builder().build().launchUrl(context, url.toUri()) } }
    var openedFor by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(plex?.pinId) {
        val pinId = plex?.pinId ?: return@LaunchedEffect
        val url = plex.signInUrl ?: return@LaunchedEffect
        if (openedFor != pinId) {
            openedFor = pinId
            openPage(url)
        }
    }
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    when {
        plex == null || plex.code == null -> {
            Text(stringResource(R.string.plex_sign_in_intro), style = MaterialTheme.typography.bodyMedium, color = hint)
            Button(onClick = onStart, enabled = plex == null) { Text(stringResource(R.string.plex_sign_in)) }
        }
        plex.expired -> {
            Text(stringResource(R.string.plex_sign_in_expired), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Button(onClick = onStart) { Text(stringResource(R.string.plex_sign_in_new_code)) }
        }
        plex.servers == null -> {
            Text(stringResource(R.string.plex_sign_in_code), style = MaterialTheme.typography.bodyMedium)
            Text(
                plex.code,
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { plex.signInUrl?.let(openPage) }) { Text(stringResource(R.string.plex_sign_in_open)) }
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.plex_sign_in_waiting), style = MaterialTheme.typography.bodySmall, color = hint)
            }
        }
        plex.servers.isEmpty() -> {
            Text(
                stringResource(if (plex.serverMissing) R.string.plex_server_not_in_account else R.string.plex_no_servers),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        else -> PlexServerList(plex.servers, plex.selected, onSelect)
    }
}

@Composable
private fun PlexServerList(servers: List<PlexServerChoice>, selected: String?, onSelect: (String) -> Unit) {
    Text(stringResource(R.string.plex_servers), style = MaterialTheme.typography.titleSmall)
    Column(Modifier.selectableGroup()) {
        servers.forEach { server ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minTouchSize())
                    .selectable(selected = server.machineId == selected, role = Role.RadioButton, onClick = { onSelect(server.machineId) }),
            ) {
                RadioButton(selected = server.machineId == selected, onClick = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(server.name, style = MaterialTheme.typography.bodyLarge)
                    if (!server.owned) {
                        Text(
                            stringResource(R.string.plex_server_shared),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * First step of a new server: which kind it is, one row each with a line of explanation (`datasource_webdav_plex.md` 2.5). A list
 * rather than segmented buttons, which had no room for more than four types.
 */
@Composable
private fun ServerTypeList(onSelect: (SourceType) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        Text(
            stringResource(R.string.add_server_choose_type),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        SERVER_TYPES.forEach { option ->
            ListItem(
                headlineContent = { Text(stringResource(option.name)) },
                supportingContent = { Text(stringResource(option.summary)) },
                modifier = Modifier.clickable { onSelect(option.type) },
            )
        }
    }
}

private class ServerTypeOption(val type: SourceType, @param:StringRes val name: Int, @param:StringRes val summary: Int)

private val SERVER_TYPES = listOf(
    ServerTypeOption(SourceType.SUBSONIC, R.string.add_server_type_subsonic, R.string.add_server_type_subsonic_summary),
    ServerTypeOption(SourceType.JELLYFIN, R.string.add_server_type_jellyfin, R.string.add_server_type_jellyfin_summary),
    ServerTypeOption(SourceType.EMBY, R.string.add_server_type_emby, R.string.add_server_type_emby_summary),
    ServerTypeOption(SourceType.PLEX, R.string.add_server_type_plex, R.string.add_server_type_plex_summary),
    ServerTypeOption(SourceType.WEBDAV, R.string.add_server_type_webdav, R.string.add_server_type_webdav_summary),
)

/** The port a server listens on unless it was changed, for the example address. */
private val SourceType.usualPort: Int
    get() = when (this) {
        SourceType.JELLYFIN, SourceType.EMBY -> 8096
        else -> 4533
    }

/** Jellyfin and Emby: the password is only used to sign in, the token is stored. */
private val SourceType.signsIn: Boolean get() = this == SourceType.JELLYFIN || this == SourceType.EMBY

/** [address]: as typed; a timeout on the home network without the permission says so instead (review5 P4). */
@Composable
fun ResultText(result: ConnectionResult, type: SourceType, address: String) {
    when (rememberHomeNetworkError(result, result is ConnectionResult.Unreachable, address)) {
        HomeNetworkError.BLOCKED -> return HomeNetworkBlockedHint()
        HomeNetworkError.GRANTED_SINCE -> return
        HomeNetworkError.NONE -> Unit
    }
    if (result is ConnectionResult.Unreachable) return ErrorWithDetails(stringResource(unreachableText(result.cause)), result.reason)
    val (text, isError) = when (result) {
        is ConnectionResult.Success ->
            stringResource(R.string.add_server_success, result.serverName, result.serverVersion.orEmpty()) to false
        ConnectionResult.InvalidUrl -> stringResource(R.string.add_server_invalid_url) to true
        ConnectionResult.WrongCredentials ->
            stringResource(if (type == SourceType.PLEX) R.string.plex_wrong_token else R.string.add_server_wrong_credentials) to true
        ConnectionResult.CredentialsNeeded ->
            stringResource(if (type == SourceType.PLEX) R.string.plex_credentials_needed else R.string.add_server_credentials_needed) to true
        ConnectionResult.UnexpectedServer -> stringResource(notServerText(type)) to true
        // Handled above, with its details.
        is ConnectionResult.Unreachable -> return
        is ConnectionResult.ServerError ->
            stringResource(R.string.add_server_server_error, result.code, result.message.orEmpty()) to true
        // Only for the moment until the existing server's form opens.
        is ConnectionResult.AlreadySetUp -> stringResource(R.string.add_server_already_set_up) to false
        // Shown with the HTTP checkbox instead (the view model doesn't keep it as a result).
        is ConnectionResult.PlexOnlyUnencrypted -> return
        ConnectionResult.SecretNotStored -> stringResource(R.string.secret_not_stored) to true
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

@Preview(showBackground = true)
@Composable
private fun ServerFormContentPreview() {
    EarLoftTheme {
        ServerFormContent(
            state = ServerFormUiState(
                typeChosen = true,
                url = "http://10.0.2.2:4533",
                username = "kal",
                password = "x",
                result = ConnectionResult.Success("navidrome", "0.64.2"),
            ),
            onBack = {},
            onTypeChange = {},
            onNameChange = {},
            onUrlChange = {},
            onUsernameChange = {},
            onPasswordChange = {},
            onAllowHttpChange = {},
            onAutoDownloadChange = {},
            onSave = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ServerFormEditPreview() {
    EarLoftTheme {
        ServerFormContent(
            state = ServerFormUiState(
                isEditing = true,
                name = "Navidrome",
                url = "https://musik.example.de/",
                username = "kal",
                hasStoredPassword = true,
                autoDownload = true,
            ),
            onBack = {},
            onTypeChange = {},
            onNameChange = {},
            onUrlChange = {},
            onUsernameChange = {},
            onPasswordChange = {},
            onAllowHttpChange = {},
            onAutoDownloadChange = {},
            onSave = {},
        )
    }
}
