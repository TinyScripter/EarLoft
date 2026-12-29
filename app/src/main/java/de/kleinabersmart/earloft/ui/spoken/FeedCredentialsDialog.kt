package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.PasswordField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * User name and password of a protected feed (concept 12.10): when adding after a 401 and from the
 * subscription settings. [feedUrl] names the host they are sent to; with `http://` the dialog warns. [onRemove] only if some
 * are already stored.
 */
@Composable
fun FeedCredentialsDialog(
    feedUrl: String,
    rejected: Boolean,
    onConfirm: (PodcastRepository.Credentials) -> Unit,
    onDismiss: () -> Unit,
    initialUsername: String = "",
    onRemove: (() -> Unit)? = null,
) {
    var username by rememberSaveable { mutableStateOf(initialUsername) }
    // Only in memory, like the passwords of the servers (H21): the saved state leaves the process (review2 J52).
    var password by remember { mutableStateOf("") }
    val ready = username.isNotBlank() && password.isNotEmpty()
    val confirm = { if (ready) onConfirm(PodcastRepository.Credentials(username.trim(), password)) }
    val host = normalizeFeedUrl(feedUrl)?.host ?: feedUrl
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_credentials_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.podcast_credentials_message, host))
                if (isUnencrypted(feedUrl)) {
                    Text(
                        stringResource(R.string.podcast_credentials_http),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(UiR.string.add_server_username)) },
                    singleLine = true,
                    isError = rejected,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                )
                PasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = stringResource(UiR.string.add_server_password),
                    imeAction = ImeAction.Done,
                    onDone = { confirm() },
                    showToggle = false,
                    isError = rejected,
                    supportingText = if (rejected) {
                        { Text(stringResource(R.string.podcast_credentials_rejected)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = confirm, enabled = ready) { Text(stringResource(R.string.podcast_credentials_confirm)) }
        },
        dismissButton = {
            Row {
                if (onRemove != null) {
                    TextButton(onClick = onRemove) { Text(stringResource(UiR.string.action_remove), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) }
            }
        },
    )
}
