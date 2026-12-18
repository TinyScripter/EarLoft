package de.kleinabersmart.earloft.core.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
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

/** "Server unreachable", with the reason in brackets only if there is one (review4 T34: otherwise "()"). */
@Composable
fun unreachableText(reason: String?): String =
    if (reason.isNullOrBlank()) stringResource(R.string.add_server_unreachable_plain) else stringResource(R.string.add_server_unreachable, reason)
