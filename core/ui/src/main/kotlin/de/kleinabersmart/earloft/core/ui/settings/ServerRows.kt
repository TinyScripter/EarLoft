package de.kleinabersmart.earloft.core.ui.settings

import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.isSpecified
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.data.R as DataR
import de.kleinabersmart.earloft.core.data.sync.LibraryScanWorker
import de.kleinabersmart.earloft.core.data.sync.LongScanState
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.ServerInfo
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.SpokenServer
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.ui.components.FullTouchTargets
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LocalIconSize
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkSettingsButton
import de.kleinabersmart.earloft.core.ui.permission.blockedByHomeNetwork
import de.kleinabersmart.earloft.core.ui.permission.rememberLocalNetworkGranted
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookItem

data class ServerItem(
    val server: ServerInfo,
    /** Reason for the last failed sync. */
    val error: SyncFailure?,
    /** The stored password is no longer readable; the user has to re-enter it when editing. */
    val passwordLost: Boolean = false,
    /** Everything from this server is downloaded automatically. */
    val autoDownload: Boolean = false,
    /** Plex replaces the files' tags with online data ("Prefer local metadata" off); a hint how to change it. */
    val replacesTags: Boolean = false,
    /** The share is read by the scan worker, or waits for Wi-Fi to be. */
    val longScan: LongScanState? = null,
)


/**
 * Sync and on/off of a server row (music and Audiobookshelf alike). Removing is in the server's edit form, not next to the
 * switch where it was easy to hit by mistake. The switch carries the server's name for TalkBack.
 */
@Composable
private fun ServerRowActions(name: String, enabled: Boolean, syncLabel: String, onSyncNow: () -> Unit, onEnabledChange: (Boolean) -> Unit) {
    val iconSize = LocalIconSize.current
    // Two controls side by side: in the car each gets its own full touch target.
    FullTouchTargets {
        Row {
            if (enabled) {
                IconButton(onClick = onSyncNow, modifier = Modifier.align(Alignment.CenterVertically)) {
                    // With the server's name, like the switch: several rows otherwise all read "Sync now" (review2 J97).
                    Icon(
                        painterResource(DesignR.drawable.ic_sync),
                        contentDescription = stringResource(R.string.action_for_item, syncLabel, name),
                        modifier = if (iconSize.isSpecified) Modifier.size(iconSize) else Modifier,
                    )
                }
            }
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                modifier = Modifier.align(Alignment.CenterVertically).padding(start = 4.dp).semantics { contentDescription = name },
            )
        }
    }
}

/** On narrow phones the buttons sit below the text, otherwise there's hardly any width left for name and address. */
@Composable
private fun narrowServerRow(): Boolean = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < 400.dp

@Composable
fun ServerRow(
    item: ServerItem,
    onEdit: () -> Unit,
    onSyncNow: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val server = item.server
    val narrow = narrowServerRow()
    val actions: @Composable () -> Unit = {
        ServerRowActions(server.name, server.enabled, stringResource(R.string.server_sync_now), onSyncNow, onEnabledChange)
    }
    ListItem(
        modifier = Modifier.clickable(onClickLabel = stringResource(R.string.server_edit), onClick = onEdit),
        headlineContent = { Text(server.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                val account = server.username
                val address = readableAddress(server.baseUrl)
                Text(
                    if (account != null) stringResource(R.string.server_account_at_address, account, address) else address,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // A switched-off server is not an error, as in the book server rows (review2 J64).
                val isError = server.enabled && (item.passwordLost || item.error != null)
                val homeNetworkBlocked = server.enabled && !item.passwordLost &&
                    blockedByHomeNetwork(item.error is SyncFailure.Unreachable, server.baseUrl, rememberLocalNetworkGranted())
                val status = when {
                    !server.enabled -> stringResource(R.string.server_disabled)
                    item.passwordLost -> stringResource(R.string.server_password_lost)
                    homeNetworkBlocked -> stringResource(R.string.server_sync_failed, stringResource(R.string.sync_failed_home_network))
                    item.error != null -> stringResource(R.string.server_sync_failed, syncFailureText(item.error, server.type))
                    item.longScan == LongScanState.Waiting -> stringResource(DataR.string.library_scan_waiting)
                    item.longScan is LongScanState.Running -> LibraryScanWorker.progressText(LocalContext.current, item.longScan)
                    // 1: after a migration the full sync is due (`EarLoftDatabase.SeveralGenres`), not a point in time.
                    server.lastFullSyncAt <= 1L -> stringResource(R.string.server_never_synced)
                    else -> {
                        val ageMs = System.currentTimeMillis() - server.lastFullSyncAt
                        if (ageMs < MINUTE_MS) {
                            stringResource(R.string.server_synced_just_now)
                        } else {
                            stringResource(R.string.server_last_sync, relativeAge(ageMs))
                        }
                    }
                }
                Text(
                    status,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = STATUS_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
                if (homeNetworkBlocked) HomeNetworkSettingsButton()
                if (server.enabled && item.replacesTags) {
                    Text(stringResource(R.string.plex_replaces_tags), style = MaterialTheme.typography.bodySmall)
                }
                if (item.autoDownload) {
                    Text(stringResource(R.string.server_auto_download), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (narrow) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
            }
        },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_cloud), contentDescription = null) },
        trailingContent = if (narrow) null else actions,
    )
}

/**
 * An Audiobookshelf server, built like [ServerRow]: name, address, state (off, key or login lost, last sync), sync and switch;
 * with several book libraries their checkboxes below. A tap opens the edit form.
 */
@Composable
fun AbsServerRow(
    server: SpokenServer,
    keyLost: Boolean,
    failure: SyncFailure?,
    onEdit: () -> Unit,
    onSyncNow: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onLibraryShown: (libraryId: String, shown: Boolean) -> Unit,
) {
    val narrow = narrowServerRow()
    val actions: @Composable () -> Unit = {
        ServerRowActions(server.name, server.enabled, stringResource(R.string.spoken_abs_sync), onSyncNow, onEnabledChange)
    }
    Column {
        ListItem(
            modifier = Modifier.clickable(onClickLabel = stringResource(R.string.server_edit), onClick = onEdit),
            headlineContent = { Text(server.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column {
                    Text(readableAddress(server.baseUrl), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val homeNetworkBlocked = server.enabled && !keyLost &&
                        blockedByHomeNetwork(failure is SyncFailure.Unreachable, server.baseUrl, rememberLocalNetworkGranted())
                    val status = when {
                        !server.enabled -> stringResource(R.string.server_disabled)
                        keyLost -> stringResource(if (server.openId) R.string.spoken_abs_login_lost else R.string.spoken_abs_key_lost)
                        homeNetworkBlocked -> stringResource(R.string.server_sync_failed, stringResource(R.string.sync_failed_home_network))
                        // The sync error as with music servers (review H39); a rejected key or sign-in says what to renew.
                        failure == SyncFailure.WrongCredentials ->
                            stringResource(if (server.openId) R.string.spoken_abs_login_lost else R.string.spoken_abs_error_auth)
                        failure != null -> stringResource(R.string.server_sync_failed, syncFailureText(failure, type = null))
                        server.lastFullSyncAt <= 0L -> stringResource(R.string.server_never_synced)
                        else -> {
                            val ageMs = System.currentTimeMillis() - server.lastFullSyncAt
                            if (ageMs < MINUTE_MS) stringResource(R.string.server_synced_just_now) else stringResource(R.string.server_last_sync, relativeAge(ageMs))
                        }
                    }
                    Text(
                        status,
                        color = if ((keyLost || failure != null) && server.enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = STATUS_LINES,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (homeNetworkBlocked) HomeNetworkSettingsButton()
                    if (narrow) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
                }
            },
            leadingContent = { Icon(painterResource(DesignR.drawable.ic_book), contentDescription = null) },
            trailingContent = if (narrow) null else actions,
        )
        // Several book libraries: each can be deselected (books_improvements M3); the last one shown stays.
        if (server.libraries.size > 1) {
            Text(
                stringResource(R.string.spoken_abs_libraries),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 56.dp, top = 4.dp),
            )
            val shownCount = server.libraries.count { it.shown }
            server.libraries.forEach { library ->
                val locked = library.shown && shownCount == 1
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minTouchSize())
                        .toggleable(
                            value = library.shown,
                            enabled = server.enabled && !locked,
                            role = Role.Checkbox,
                            onValueChange = { onLibraryShown(library.libraryId, it) },
                        )
                        .padding(start = 44.dp, end = 16.dp),
                ) {
                    Checkbox(checked = library.shown, onCheckedChange = null, enabled = server.enabled && !locked)
                    Text(library.name, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/**
 * A WebDAV share with audiobooks (`datasource_webdav_plex.md` 5.6), built like [AbsServerRow]: name, account and address, state (off,
 * password lost, sync error, long scan, last sync), sync and switch. A tap opens the edit form.
 */
@Composable
fun WebDavBookRow(
    item: WebDavBookItem,
    onEdit: () -> Unit,
    onSyncNow: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val server = item
    val narrow = narrowServerRow()
    val actions: @Composable () -> Unit = {
        ServerRowActions(server.name, server.enabled, stringResource(R.string.spoken_abs_sync), onSyncNow, onEnabledChange)
    }
    ListItem(
        modifier = Modifier.clickable(onClickLabel = stringResource(R.string.server_edit), onClick = onEdit),
        headlineContent = { Text(server.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(
                    stringResource(R.string.server_account_at_address, server.username, readableAddress(server.baseUrl)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val failure = item.failure
                val homeNetworkBlocked = server.enabled && !item.passwordLost &&
                    blockedByHomeNetwork(failure is SyncFailure.Unreachable, server.baseUrl, rememberLocalNetworkGranted())
                val status = when {
                    !server.enabled -> stringResource(R.string.server_disabled)
                    item.passwordLost -> stringResource(R.string.server_password_lost)
                    homeNetworkBlocked -> stringResource(R.string.server_sync_failed, stringResource(R.string.sync_failed_home_network))
                    failure != null -> stringResource(R.string.server_sync_failed, syncFailureText(failure, SourceType.WEBDAV))
                    item.longScan == LongScanState.Waiting -> stringResource(DataR.string.library_scan_waiting)
                    item.longScan is LongScanState.Running -> LibraryScanWorker.progressText(LocalContext.current, item.longScan)
                    server.lastFullSyncAt <= 0L -> stringResource(R.string.server_never_synced)
                    else -> {
                        val ageMs = System.currentTimeMillis() - server.lastFullSyncAt
                        if (ageMs < MINUTE_MS) stringResource(R.string.server_synced_just_now) else stringResource(R.string.server_last_sync, relativeAge(ageMs))
                    }
                }
                Text(
                    status,
                    color = if (server.enabled && (item.passwordLost || failure != null)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = STATUS_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
                if (homeNetworkBlocked) HomeNetworkSettingsButton()
                if (narrow) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
            }
        },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_folder), contentDescription = null) },
        trailingContent = if (narrow) null else actions,
    )
}

/** Room for "Last update failed" with what to check, also in the longer languages. */
private const val STATUS_LINES = 4

const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/** "5 minutes ago" – our own texts instead of `DateUtils`, which follows the system language. */
@Composable
fun relativeAge(ageMs: Long): String = when {
    ageMs < HOUR_MS -> (ageMs / MINUTE_MS).toInt().let { pluralStringResource(R.plurals.age_minutes, it, it) }
    ageMs < DAY_MS -> (ageMs / HOUR_MS).toInt().let { pluralStringResource(R.plurals.age_hours, it, it) }
    else -> (ageMs / DAY_MS).toInt().let { pluralStringResource(R.plurals.age_days, it, it) }
}

/** The same texts as for the connection test in the server form. [type] `null`: an Audiobookshelf server. */
@Composable
private fun syncFailureText(failure: SyncFailure, type: SourceType?): String = when (failure) {
    SyncFailure.WrongCredentials -> stringResource(R.string.add_server_wrong_credentials)
    SyncFailure.UnexpectedServer -> stringResource(if (type == null) R.string.spoken_abs_error_not_server else notServerText(type))
    is SyncFailure.Unreachable -> stringResource(unreachableText(failure.cause))
    is SyncFailure.ServerError -> stringResource(R.string.add_server_server_error, failure.code, failure.message.orEmpty())
    is SyncFailure.LibraryChanged -> stringResource(R.string.sync_failed_library_changed, failure.libraryName)
    SyncFailure.PermissionMissing -> stringResource(R.string.sync_failed_permission)
    SyncFailure.LocalUnavailable -> stringResource(R.string.sync_failed_local_unavailable)
    // The exception text is technical and English; it is in the log.
    is SyncFailure.Other -> stringResource(R.string.sync_failed_other)
}
