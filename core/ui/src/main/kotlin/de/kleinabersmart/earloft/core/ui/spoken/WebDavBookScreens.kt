package de.kleinabersmart.earloft.core.ui.spoken

import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.PasswordField
import de.kleinabersmart.earloft.core.ui.components.RemoveServerButton
import de.kleinabersmart.earloft.core.ui.settings.ResultText
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.pageBarHeight
import de.kleinabersmart.earloft.core.ui.components.rememberDiscardGuard
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkRequester
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.ui.components.UsernameField
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkRequestHint
import de.kleinabersmart.earloft.core.ui.settings.AddressExample

/**
 * Create ([serverId] `null`) or edit a WebDAV share with audiobooks (`datasource_webdav_plex.md` 5.6): address of the folder, user,
 * password, name. With music shares set up, their sign-in can be taken over (decision E3); the folder is then usually another one
 * on the same server.
 */
@Composable
fun WebDavBookFormScreen(
    serverId: String?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WebDavBookFormViewModel = hiltViewModel<WebDavBookFormViewModel, WebDavBookFormViewModel.Factory> { it.create(serverId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) {
        if (state.done) onDone()
    }
    val askAndSave = rememberHomeNetworkRequester { viewModel.save() }
    WebDavBookFormContent(
        state = state,
        onBack = onDone,
        onNameChange = viewModel::onNameChange,
        onUrlChange = viewModel::onUrlChange,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onAllowHttpChange = viewModel::onAllowHttpChange,
        onCopyFrom = viewModel::copyFrom,
        onSave = { askAndSave(state.url) },
        onRemove = viewModel::remove,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebDavBookFormContent(
    state: WebDavBookFormState,
    onBack: () -> Unit,
    onNameChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onAllowHttpChange: (Boolean) -> Unit,
    onCopyFrom: (MusicShare) -> Unit,
    onSave: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val close = rememberDiscardGuard(dirty = state.isDirty, onClose = onBack)
    Column(modifier.fillMaxSize().readableWidth(LocalPageMaxWidth.current)) {
        TopAppBar(
            title = { Text(stringResource(if (state.isEditing) R.string.webdav_books_edit_title else R.string.webdav_books_add_title)) },
            navigationIcon = { BackButton(close) },
            expandedHeight = pageBarHeight(),
        )
        if (state.isLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        Column(
            modifier = Modifier
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The sign-in of a music share (decision E3): a share often holds music and books in two folders of one account.
            if (!state.isEditing && state.musicShares.isNotEmpty()) {
                Text(
                    stringResource(R.string.webdav_books_copy_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.musicShares.forEach { share ->
                        FilterChip(
                            selected = state.copyFrom?.sourceId == share.sourceId,
                            onClick = { onCopyFrom(share) },
                            label = { Text(share.name) },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.url,
                onValueChange = onUrlChange,
                label = { Text(stringResource(R.string.spoken_abs_url)) },
                supportingText = {
                    Column {
                        Text(stringResource(R.string.webdav_books_url_help))
                        AddressExample(stringResource(R.string.webdav_books_url_hint))
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            UsernameField(
                value = state.username,
                onValueChange = onUsernameChange,
                label = stringResource(R.string.add_server_username),
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordField(
                value = state.password,
                onValueChange = onPasswordChange,
                label = stringResource(R.string.add_server_password),
                imeAction = ImeAction.Next,
                supportingText = when {
                    state.copyFrom != null && state.password.isEmpty() -> {
                        { Text(stringResource(R.string.webdav_books_copied_password, state.copyFrom.name)) }
                    }
                    !state.isEditing -> null
                    state.hasStoredPassword -> {
                        { Text(stringResource(R.string.edit_server_password_keep)) }
                    }
                    else -> {
                        { Text(stringResource(R.string.edit_server_password_required)) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.name,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.add_server_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (state.canSubmit) onSave() }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.isHttp) {
                Text(
                    stringResource(R.string.webdav_http_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minTouchSize())
                        .toggleable(value = state.allowHttp, role = Role.Checkbox, onValueChange = onAllowHttpChange),
                ) {
                    Checkbox(checked = state.allowHttp, onCheckedChange = null)
                    Text(stringResource(R.string.add_server_allow_http), modifier = Modifier.padding(start = 8.dp))
                }
            }
            HomeNetworkRequestHint(state.url)
            state.result?.let { ResultText(it, SourceType.WEBDAV, state.url) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onSave, enabled = state.canSubmit) {
                    Text(stringResource(if (state.isEditing) R.string.add_server_save else R.string.spoken_abs_connect))
                }
                if (state.isBusy) CircularProgressIndicator(Modifier.size(24.dp))
            }
            Spacer(Modifier.size(16.dp))
            if (state.isEditing) {
                RemoveServerButton(
                    title = stringResource(R.string.server_remove_title, state.name),
                    text = stringResource(R.string.webdav_books_remove_text),
                    onRemove = onRemove,
                    enabled = !state.isBusy,
                )
                Spacer(Modifier.size(16.dp))
            }
        }
    }
}
