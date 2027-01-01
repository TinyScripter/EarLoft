package de.kleinabersmart.earloft.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.common.foldedSortKey
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.network.podcast.ardsounds.DEFAULT_RSS_BRIDGE
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectory
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.components.launchOrHint
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.ui.permission.audioProblem
import de.kleinabersmart.earloft.ui.permission.rememberAudioPermissionRequester
import de.kleinabersmart.earloft.ui.recap.RecapSwitchRow
import de.kleinabersmart.earloft.ui.spoken.OpmlImportDialog
import de.kleinabersmart.earloft.ui.spoken.PodcastArt
import de.kleinabersmart.earloft.ui.spoken.countryName
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.ui.spoken.summary

/**
 * Settings → Podcasts → Sources: adding a podcast and the way to the archived ones, updating, the directories for finding podcasts
 * and podcasts on the device (podcasts have no servers, the feeds live in the library).
 */
@Composable
internal fun PodcastSourcesSettings(
    onBack: () -> Unit,
    onAddPodcast: () -> Unit,
    onOpenArchived: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingRefresh by rememberSaveable { mutableStateOf(false) }
    var choosingCountry by rememberSaveable { mutableStateOf(false) }
    // Enable only with the permission, otherwise the switch would stay on and nothing would appear.
    val requestAudioPermission = rememberAudioPermissionRequester { granted ->
        if (granted) viewModel.setUseLocalPodcasts(true)
    }

    SettingsTopicPage(SpokenMode.PODCASTS, SettingsTopic.SOURCES, onBack, modifier) {
        group("subscriptions") {
            row("podcast-add") {
                ClickRow(
                    title = stringResource(R.string.podcast_add),
                    value = stringResource(R.string.settings_podcast_add_summary),
                    icon = DesignR.drawable.ic_add,
                    onClick = onAddPodcast,
                )
            }
            val archived = state.archivedPodcasts.size
            if (archived > 0) row("archived") {
                ClickRow(
                    title = stringResource(R.string.settings_section_archived),
                    value = pluralStringResource(R.plurals.settings_podcast_count, archived, archived),
                    icon = DesignR.drawable.ic_archive,
                    onClick = onOpenArchived,
                )
            }
        }

        group("refresh", R.string.settings_section_refresh) {
            row("podcast-refresh") {
                ClickRow(
                    title = stringResource(R.string.settings_podcast_refresh),
                    value = podcastRefreshLabel(state.podcastRefreshHours),
                    icon = DesignR.drawable.ic_sync,
                    onClick = { choosingRefresh = true },
                )
            }
            row("refresh-podcasts") { RefreshRow(stringResource(R.string.settings_refresh_podcasts), viewModel::refreshPodcasts) }
        }

        group("directories", R.string.settings_section_directories) {
            state.podcastDirectories.forEach { directory ->
                row("directory-${directory.name}") {
                    SwitchRow(
                        title = stringResource(directory.label),
                        summary = stringResource(directory.summary),
                        icon = DesignR.drawable.ic_search,
                        checked = directory in state.enabledPodcastDirectories,
                        onCheckedChange = { viewModel.setPodcastDirectory(directory, it) },
                    )
                }
                // The country belongs to Apple and is therefore right below its switch.
                if (directory == PodcastDirectory.APPLE && directory in state.enabledPodcastDirectories) {
                    row("apple-country") {
                        ClickRow(
                            title = stringResource(R.string.settings_directory_apple_country),
                            value = countryName(state.appleCountry),
                            icon = DesignR.drawable.ic_search,
                            onClick = { choosingCountry = true },
                        )
                    }
                }
            }
        }

        group("local", R.string.settings_section_on_device) {
            row("local-podcasts") {
                SwitchRow(
                    title = stringResource(R.string.settings_local_podcasts),
                    summary = stringResource(R.string.settings_local_podcasts_summary),
                    icon = DesignR.drawable.ic_podcasts,
                    checked = state.useLocalPodcasts,
                    onCheckedChange = { enabled ->
                        if (enabled) requestAudioPermission() else viewModel.setUseLocalPodcasts(false)
                    },
                    problem = requestAudioPermission.audioProblem(),
                )
            }
        }
    }

    if (choosingCountry) {
        val choices = remember(state.appleCountry) {
            (PodcastSettings.APPLE_COUNTRY_CHOICES + state.appleCountry).distinct()
                .sortedBy { countryName(it).foldedSortKey() }
        }
        ChoiceDialog(
            title = stringResource(R.string.settings_directory_apple_country),
            options = choices,
            selected = state.appleCountry,
            label = { countryName(it) },
            onSelect = {
                viewModel.setAppleCountry(it)
                choosingCountry = false
            },
            onDismiss = { choosingCountry = false },
        )
    }
    if (choosingRefresh) {
        ChoiceDialog(
            title = stringResource(R.string.settings_podcast_refresh),
            options = PodcastSettings.REFRESH_HOUR_CHOICES,
            selected = state.podcastRefreshHours,
            label = { podcastRefreshLabel(it) },
            onSelect = {
                viewModel.setPodcastRefreshHours(it)
                choosingRefresh = false
            },
            onDismiss = { choosingRefresh = false },
        )
    }
}

/** Settings → Podcasts → Sources → Archived subscriptions: reactivate or end them for good. */
@Composable
fun ArchivedPodcastsScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var feedToReactivate by rememberSaveable { mutableStateOf<String?>(null) }
    var feedToDelete by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbars = LocalSnackbars.current

    SettingsPage(
        title = stringResource(R.string.settings_section_archived),
        onBack = onBack,
        modifier = modifier,
        subtitle = stringResource(areaTitle(SpokenMode.PODCASTS)),
    ) {
        // The last one reactivated or removed: the page stays and says so.
        if (state.archivedPodcasts.isEmpty()) item(key = "none") { EmptyHint(stringResource(R.string.settings_archived_none)) }
        group("archived") {
            state.archivedPodcasts.forEach { feed ->
                row("archived-${feed.id}") {
                    ListItem(
                        headlineContent = { Text(feed.title) },
                        supportingContent = { Text(stringResource(R.string.settings_archived_summary)) },
                        leadingContent = { PodcastArt(feed.imageUrl, Modifier.size(40.dp)) },
                        trailingContent = {
                            IconButton(onClick = { feedToDelete = feed.id }) {
                                Icon(
                                    painterResource(DesignR.drawable.ic_delete),
                                    contentDescription = stringResource(R.string.settings_archived_delete),
                                )
                            }
                        },
                        modifier = Modifier.clickable { feedToReactivate = feed.id },
                    )
                }
            }
        }
    }

    state.archivedPodcasts.firstOrNull { it.id == feedToReactivate }?.let { feed ->
        val reactivatedText = stringResource(R.string.podcast_reactivated, feed.title)
        AlertDialog(
            onDismissRequest = { feedToReactivate = null },
            title = { Text(stringResource(R.string.podcast_reactivate_title)) },
            text = { Text(stringResource(R.string.podcast_reactivate_message, feed.title)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.reactivatePodcast(feed.id)
                    snackbars.show(reactivatedText)
                    feedToReactivate = null
                }) { Text(stringResource(R.string.podcast_reactivate)) }
            },
            dismissButton = {
                TextButton(onClick = { feedToReactivate = null }) { Text(stringResource(UiR.string.action_cancel)) }
            },
        )
    }

    state.archivedPodcasts.firstOrNull { it.id == feedToDelete }?.let { feed ->
        AlertDialog(
            onDismissRequest = { feedToDelete = null },
            title = { Text(stringResource(R.string.podcast_delete_archived_title)) },
            text = { Text(stringResource(R.string.podcast_delete_archived_message, feed.title)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.deleteArchivedPodcast(feed.id)
                    feedToDelete = null
                }) { Text(stringResource(R.string.podcast_unsubscribe)) }
            },
            dismissButton = {
                TextButton(onClick = { feedToDelete = null }) { Text(stringResource(UiR.string.action_cancel)) }
            },
        )
    }
}

/** Settings → Podcasts → Playback. */
@Composable
internal fun PodcastPlaybackSettings(
    onBack: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    SettingsTopicPage(SpokenMode.PODCASTS, SettingsTopic.PLAYBACK, onBack, modifier) {
        group("playback") {
            row("podcast-effects") {
                Column {
                    EffectRows(state.podcastEffects, "podcast", viewModel::setPodcastEffects)
                }
            }
            row("podcast-auto-play-next") {
                SwitchRow(
                    title = stringResource(R.string.settings_podcast_auto_play_next),
                    summary = stringResource(R.string.settings_podcast_auto_play_next_summary),
                    icon = DesignR.drawable.ic_playlist_play,
                    checked = state.podcastAutoPlayNext,
                    onCheckedChange = viewModel::setPodcastAutoPlayNext,
                )
            }
            row("sleep-timer") { SleepTimerRow(state.autoSleepTimer, onOpenSleepTimer) }
        }

        group("skip", R.string.settings_section_skip) {
            row("podcast-seek") {
                Column {
                    SeekRows(state.podcastSeek, "podcast", viewModel::setPodcastSeek)
                }
            }
        }

        group("resume", R.string.settings_section_resume) {
            row("podcast-resume") {
                Column {
                    ResumeRows(state.podcastResume, DesignR.drawable.ic_podcasts, "podcast", viewModel::setPodcastResume)
                }
            }
        }
    }
}

/** Settings → Podcasts → Appearance: Home and Library, the episode lists and the year review. */
@Composable
internal fun PodcastAppearanceSettings(
    onBack: () -> Unit,
    onCustomize: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    SettingsTopicPage(SpokenMode.PODCASTS, SettingsTopic.APPEARANCE, onBack, modifier) {
        group("appearance") {
            row("customize") { CustomizeRow(onCustomize) }
            row("podcast-swipe") {
                SwitchRow(
                    title = stringResource(R.string.settings_podcast_swipe),
                    summary = stringResource(R.string.settings_podcast_swipe_summary),
                    icon = DesignR.drawable.ic_swipe,
                    checked = state.podcastSwipeActions,
                    onCheckedChange = viewModel::setPodcastSwipeActions,
                )
            }
            row("recap") { RecapSwitchRow(SpokenMode.PODCASTS) }
        }
    }
}

/** Settings → Podcasts → Downloads and mobile data. */
@Composable
internal fun PodcastDownloadSettings(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val mobileData = rememberHasMobileData()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingDeleteHeard by rememberSaveable { mutableStateOf(false) }
    var choosingAutoCount by rememberSaveable { mutableStateOf(false) }
    var choosingEpisodeLimit by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.PODCASTS, SettingsTopic.DOWNLOADS, onBack, modifier) {
        // Without mobile data the group has no rows and is left out.
        group("mobile", R.string.settings_section_mobile_data) {
            if (mobileData) row("podcast-mobile") {
                SwitchRow(
                    title = stringResource(R.string.settings_podcast_mobile),
                    summary = stringResource(R.string.settings_podcast_mobile_summary),
                    icon = DesignR.drawable.ic_signal_cellular,
                    checked = state.podcastMobileData,
                    onCheckedChange = viewModel::setPodcastMobileData,
                )
            }
            if (mobileData) row("ask-mobile-stream") { AskMobileStreamRow(state.askBeforeMobileStreaming, viewModel::setAskBeforeMobileStreaming) }
        }

        group("auto", R.string.settings_section_auto_downloads) {
            row("podcast-auto-new") {
                SwitchRow(
                    title = stringResource(R.string.settings_podcast_auto_new),
                    summary = stringResource(R.string.settings_podcast_auto_new_summary),
                    icon = DesignR.drawable.ic_download,
                    checked = state.podcastAutoDownloadNew,
                    onCheckedChange = viewModel::setPodcastAutoDownloadNew,
                )
            }
            row("podcast-auto-count") {
                ClickRow(
                    title = stringResource(R.string.settings_podcast_auto_count),
                    value = pluralStringResource(
                        R.plurals.settings_podcast_auto_count_value,
                        state.podcastAutoDownloadCount,
                        state.podcastAutoDownloadCount,
                    ),
                    icon = DesignR.drawable.ic_download,
                    onClick = { choosingAutoCount = true },
                )
            }
        }

        group("storage", R.string.settings_section_storage) {
            row("podcast-delete-heard") {
                ClickRow(
                    title = stringResource(R.string.settings_podcast_delete_heard),
                    value = podcastDeleteHeardLabel(state.podcastDeleteHeardDays),
                    icon = DesignR.drawable.ic_delete,
                    onClick = { choosingDeleteHeard = true },
                )
            }
            row("podcast-episode-limit") {
                ClickRow(
                    title = stringResource(R.string.settings_podcast_episode_limit),
                    value = podcastEpisodeLimitLabel(state.podcastEpisodeLimitGb),
                    icon = DesignR.drawable.ic_download_done,
                    onClick = { choosingEpisodeLimit = true },
                )
            }
        }
    }

    if (choosingAutoCount) {
        ChoiceDialog(
            title = stringResource(R.string.settings_podcast_auto_count),
            options = PodcastSettings.AUTO_DOWNLOAD_COUNT_CHOICES,
            selected = state.podcastAutoDownloadCount,
            label = { pluralStringResource(R.plurals.settings_podcast_auto_count_value, it, it) },
            onSelect = {
                viewModel.setPodcastAutoDownloadCount(it)
                choosingAutoCount = false
            },
            onDismiss = { choosingAutoCount = false },
        )
    }
    if (choosingDeleteHeard) {
        ChoiceDialog(
            title = stringResource(R.string.settings_podcast_delete_heard),
            options = PodcastSettings.DELETE_HEARD_CHOICES,
            selected = state.podcastDeleteHeardDays,
            label = { podcastDeleteHeardLabel(it) },
            onSelect = {
                viewModel.setPodcastDeleteHeardDays(it)
                choosingDeleteHeard = false
            },
            onDismiss = { choosingDeleteHeard = false },
        )
    }
    if (choosingEpisodeLimit) {
        ChoiceDialog(
            title = stringResource(R.string.settings_podcast_episode_limit),
            options = PodcastSettings.EPISODE_LIMIT_CHOICES_GB,
            selected = state.podcastEpisodeLimitGb,
            label = { podcastEpisodeLimitLabel(it) },
            description = stringResource(R.string.settings_podcast_episode_limit_summary),
            onSelect = {
                viewModel.setPodcastEpisodeLimitGb(it)
                choosingEpisodeLimit = false
            },
            onDismiss = { choosingEpisodeLimit = false },
        )
    }
}

/** Settings → Podcasts → Data: import and export of the subscriptions and their progress, and resetting the statistics. */
@Composable
internal fun PodcastDataSettings(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmingStatsReset by rememberSaveable { mutableStateOf(false) }
    var editingBridge by rememberSaveable { mutableStateOf(false) }
    // On import a dialog asks whether the subscriptions are added or replace the existing ones.
    var opmlToImport by rememberSaveable { mutableStateOf<Uri?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { opmlToImport = it }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importImportData(uri)
    }
    val databaseExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) viewModel.exportDatabase(uri)
    }
    val exportName = stringResource(R.string.settings_opml_title)
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri != null) viewModel.exportOpml(uri, exportName)
    }

    SettingsTopicPage(SpokenMode.PODCASTS, SettingsTopic.DATA, onBack, modifier) {
        group("opml", R.string.settings_section_opml) {
            row("opml-import") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_opml_import)) },
                    supportingContent = { Text(stringResource(R.string.settings_opml_import_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null) },
                    modifier = Modifier.clickable { importLauncher.launchOrHint(arrayOf("*/*"), context) },
                )
            }
            row("opml-export") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_opml_export)) },
                    supportingContent = { Text(stringResource(R.string.settings_opml_export_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_description), contentDescription = null) },
                    modifier = Modifier.clickable { exportLauncher.launchOrHint("earloft-podcasts.opml", context) },
                )
            }
            row("rss-bridge") {
                ClickRow(
                    title = stringResource(R.string.settings_rss_bridge),
                    value = state.rssBridge.ifBlank { stringResource(R.string.settings_rss_bridge_off) },
                    icon = DesignR.drawable.ic_cloud,
                    onClick = { editingBridge = true },
                )
            }
            row("db-import") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_db_import)) },
                    supportingContent = { Text(stringResource(R.string.settings_db_import_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null) },
                    modifier = Modifier.clickable { backupLauncher.launchOrHint(arrayOf("*/*"), context) },
                )
            }
            row("db-export") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_db_export)) },
                    supportingContent = { Text(stringResource(R.string.settings_db_export_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_description), contentDescription = null) },
                    modifier = Modifier.clickable { databaseExportLauncher.launchOrHint("earloft-podcasts.db", context) },
                )
            }
        }

        group("stats", R.string.settings_section_stats) {
            row("stats-reset") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_stats_reset)) },
                    supportingContent = { Text(stringResource(R.string.settings_stats_reset_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null) },
                    modifier = Modifier.clickable { confirmingStatsReset = true },
                )
            }
        }
    }

    if (confirmingStatsReset) {
        AlertDialog(
            onDismissRequest = { confirmingStatsReset = false },
            title = { Text(stringResource(R.string.settings_stats_reset_title)) },
            text = {
                val synced by viewModel.statsSynced.collectAsStateWithLifecycle()
                Text(
                    stringResource(R.string.settings_stats_reset_message) +
                        if (synced) " " + stringResource(R.string.settings_stats_reset_synced) else "",
                )
            },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.resetPodcastStats()
                    confirmingStatsReset = false
                }) { Text(stringResource(R.string.settings_stats_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingStatsReset = false }) { Text(stringResource(UiR.string.action_cancel)) }
            },
        )
    }
    opmlToImport?.let { uri ->
        OpmlImportDialog(
            countRemovals = { viewModel.opmlReplaceRemovals(uri) },
            onImport = { replace ->
                viewModel.importOpml(uri, replace)
                opmlToImport = null
            },
            onDismiss = { opmlToImport = null },
        )
    }
    if (editingBridge) {
        RssBridgeDialog(
            current = state.rssBridge,
            onSave = {
                viewModel.setRssBridge(it)
                editingBridge = false
            },
            onDismiss = { editingBridge = false },
        )
    }
}

/**
 * Address of the RSS bridge for ARD Sounds shows in the OPML export (concept 12.10). Empty disables it, "Default"
 * uses the public instance.
 */
@Composable
private fun RssBridgeDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_rss_bridge)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_rss_bridge_message), modifier = Modifier.padding(bottom = 12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.settings_rss_bridge_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { url = DEFAULT_RSS_BRIDGE }, modifier = Modifier.padding(top = 4.dp)) {
                    Text(stringResource(R.string.settings_rss_bridge_default))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(url) }) { Text(stringResource(R.string.settings_rss_bridge_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}
