package de.kleinabersmart.earloft.core.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.data.sync.UnreachableCause
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.ui.R

/** "No server of this type" – in the server form and in the server list. */
@StringRes
fun notServerText(type: SourceType): Int = when (type) {
    SourceType.JELLYFIN -> R.string.add_server_not_jellyfin
    SourceType.EMBY -> R.string.add_server_not_emby
    SourceType.PLEX -> R.string.add_server_not_plex
    SourceType.WEBDAV -> R.string.add_server_not_webdav
    SourceType.SUBSONIC, SourceType.LOCAL, SourceType.PHONE -> R.string.add_server_not_subsonic
}

/** What to check when a server can't be reached; the technical reason is only behind "Details" ([ErrorWithDetails]). */
@StringRes
fun unreachableText(cause: UnreachableCause): Int = when (cause) {
    UnreachableCause.UNKNOWN_ADDRESS -> R.string.server_unreachable_address
    UnreachableCause.NO_ANSWER -> R.string.server_unreachable_no_answer
    UnreachableCause.NOT_SECURE -> R.string.server_unreachable_not_secure
    UnreachableCause.OTHER -> R.string.add_server_unreachable_plain
}

/** An error of a form in words the user understands; [details], the original text, opens below it on request. */
@Composable
fun ErrorWithDetails(text: String, details: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (!details.isNullOrBlank()) {
            // Closed again for the next error.
            var open by rememberSaveable(text, details) { mutableStateOf(false) }
            if (open) {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                // Its label in line with the text above.
                TextButton(onClick = { open = true }, modifier = Modifier.offset(x = (-12).dp)) {
                    Text(stringResource(R.string.error_details))
                }
            }
        }
    }
}

/**
 * Example addresses below an address field: how one looks is visible before typing, not only in the focused, empty field.
 * [second], if given, shows one on the home network with the usual port.
 */
@Composable
fun AddressExample(first: String, second: String? = null) {
    Text(if (second == null) stringResource(R.string.server_address_example, first) else stringResource(R.string.server_address_examples, first, second))
}
