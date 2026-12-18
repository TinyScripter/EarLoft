package de.kleinabersmart.earloft.automotive.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.automotive.R
import de.kleinabersmart.earloft.core.model.MobileStreamQuality
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.components.AddRow
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.AbsServerRow
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.ServerRow
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.ui.settings.WebDavBookRow
import de.kleinabersmart.earloft.core.ui.settings.areaIcon
import de.kleinabersmart.earloft.core.ui.settings.areaSummary
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.core.ui.settings.streamQualityLabel
import de.kleinabersmart.earloft.core.ui.spoken.AudiobookshelfViewModel
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBooksViewModel
import de.kleinabersmart.earloft.core.ui.valueOrNull
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The car's one settings page (concept 18.4): music servers, Audiobookshelf servers and book shares with their state, each opening
 * the phone's form; the car's downloads and the quality of streams over its mobile data (concept 18.8); then the areas. Only reachable while parked: the activity isn't distraction-optimized, the car blocks it while
 * driving. A profile that may not add accounts sees the hint instead of the "Add" rows and forms.
 */
@Composable
fun CarSettingsScreen(
    onClose: () -> Unit,
    onAddServer: () -> Unit,
    onEditServer: (sourceId: String) -> Unit,
    onAddAudiobookshelf: () -> Unit,
    onEditAudiobookshelf: (serverId: String) -> Unit,
    onAddWebDavBooks: () -> Unit,
    onEditWebDavBooks: (serverId: String) -> Unit,
    onOpenDeviceSync: () -> Unit,
    onPairWithPhone: () -> Unit,
    onOpenDownloads: () -> Unit,
    viewModel: CarSettingsViewModel = hiltViewModel(),
    absViewModel: AudiobookshelfViewModel = hiltViewModel(),
    webDavViewModel: WebDavBooksViewModel = hiltViewModel(),
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val areas by viewModel.areas.collectAsStateWithLifecycle()
    val streamQuality by viewModel.streamQuality.collectAsStateWithLifecycle()
    val absServers by absViewModel.list.collectAsStateWithLifecycle()
    val absWithoutKey by absViewModel.withoutKey.collectAsStateWithLifecycle()
    val absFailures by absViewModel.failures.collectAsStateWithLifecycle()
    val webDavShares by webDavViewModel.items.collectAsStateWithLifecycle()
    val blocked = viewModel.setupBlocked
    // In a profile that may not set anything up, a row opens nothing: its form could change or remove the server.
    val edit: ((String) -> Unit) -> (String) -> Unit = { open -> { id -> if (!blocked) open(id) } }

    SettingsPage(stringResource(UiR.string.settings_title), onClose) {
        if (blocked) {
            item(key = "guest") {
                Text(
                    stringResource(R.string.car_settings_guest_profile),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
            }
        }
        // First: pairing brings the phone's servers at once (concept 18.4a); Google Drive or gpodder through the phone's page.
        group("device-sync", UiR.string.settings_device_sync) {
            if (!blocked) {
                row("pair") {
                    ClickRow(
                        title = stringResource(UiR.string.pairing_car_title),
                        value = stringResource(UiR.string.pairing_car_summary),
                        icon = DesignR.drawable.ic_phone,
                        onClick = onPairWithPhone,
                    )
                }
            }
            row("device-sync-open") {
                ClickRow(
                    title = stringResource(UiR.string.settings_device_sync),
                    value = stringResource(UiR.string.settings_device_sync_summary),
                    icon = DesignR.drawable.ic_sync,
                    onClick = onOpenDeviceSync,
                )
            }
        }
        group("music", UiR.string.settings_music) {
            val list = servers
            if (list != null && list.isEmpty() && !blocked) row("no-servers") { EmptyHint(stringResource(UiR.string.settings_no_servers)) }
            list.orEmpty().forEach { item ->
                row(item.server.sourceId) {
                    ServerRow(
                        item = item,
                        onEdit = { edit(onEditServer)(item.server.sourceId) },
                        onSyncNow = { viewModel.syncNow(item.server.sourceId) },
                        onEnabledChange = { viewModel.setServerEnabled(item.server.sourceId, it) },
                    )
                }
            }
            if (!blocked) row("add") { AddRow(stringResource(UiR.string.settings_add_server), onAddServer) }
        }
        group("books", UiR.string.settings_audiobooks) {
            if (absServers == LoadState.Failed) row("abs-failed") { LoadFailedHint() }
            absServers.valueOrNull.orEmpty().forEach { server ->
                row("abs-${server.serverId}") {
                    AbsServerRow(
                        server = server,
                        keyLost = server.serverId in absWithoutKey,
                        failure = absFailures[server.serverId],
                        onEdit = { edit(onEditAudiobookshelf)(server.serverId) },
                        onSyncNow = { absViewModel.syncNow(server.serverId) },
                        onEnabledChange = { absViewModel.setEnabled(server.serverId, it) },
                        onLibraryShown = { libraryId, shown -> absViewModel.setLibraryShown(server.serverId, libraryId, shown) },
                    )
                }
            }
            if (!blocked) row("abs-add") { AddRow(stringResource(UiR.string.spoken_abs_add), onAddAudiobookshelf) }
            webDavShares.forEach { item ->
                row("webdav-${item.serverId}") {
                    WebDavBookRow(
                        item = item,
                        onEdit = { edit(onEditWebDavBooks)(item.serverId) },
                        onSyncNow = { webDavViewModel.syncNow(item.serverId) },
                        onEnabledChange = { webDavViewModel.setEnabled(item.serverId, it) },
                    )
                }
            }
            if (!blocked) row("webdav-add") { AddRow(stringResource(UiR.string.webdav_books_add), onAddWebDavBooks) }
        }
        // The car's own downloads under one limit (concept 18.8); the phone's download settings don't apply here.
        group("downloads") {
            row("downloads-open") {
                ClickRow(
                    title = stringResource(R.string.car_downloads_title),
                    value = stringResource(R.string.car_downloads_summary),
                    icon = DesignR.drawable.ic_download,
                    onClick = onOpenDownloads,
                )
            }
        }
        // The car's own data connection counts as mobile data for streams (decision A5); on Wi-Fi they stay original.
        group("stream-quality", UiR.string.settings_mobile_stream_quality) {
            val selected = streamQuality
            MobileStreamQuality.entries.forEach { quality ->
                row("stream-${quality.name}") {
                    ListItem(
                        headlineContent = { Text(stringResource(streamQualityLabel(quality))) },
                        leadingContent = { RadioButton(selected = selected == quality, onClick = null) },
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = selected == quality,
                                role = Role.RadioButton,
                                onClick = { viewModel.setStreamQuality(quality) },
                            ),
                    )
                }
            }
        }
        // Once below the choice instead of under each converted quality: shorter to read in the car.
        item(key = "stream-quality-hint") {
            Text(
                stringResource(UiR.string.stream_quality_transcoded_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
        // As on the phone: the last enabled area can't be switched off.
        group("areas", UiR.string.settings_section_areas) {
            SpokenMode.entries.forEach { area ->
                row("area-${area.name}") {
                    val enabled = area in areas
                    SwitchRow(
                        title = stringResource(areaTitle(area)),
                        summary = stringResource(areaSummary(area)),
                        icon = areaIcon(area),
                        checked = enabled,
                        onCheckedChange = { viewModel.setAreaEnabled(area, it) },
                        enabled = !enabled || areas.size > 1,
                    )
                }
            }
        }
    }
}
