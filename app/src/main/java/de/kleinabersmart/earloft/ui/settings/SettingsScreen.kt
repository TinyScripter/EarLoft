package de.kleinabersmart.earloft.ui.settings

import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.areaIcon
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.ui.components.LocalWatchController
import de.kleinabersmart.earloft.ui.components.ScrollToTopEffect
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/**
 * Settings overview: the areas (those switched on) and the watch (only with a paired one), below what applies to the whole app.
 * Each entry opens a subpage and shows a one-line status.
 */
@Composable
fun SettingsScreen(
    onSearch: () -> Unit,
    onOpenArea: (SpokenMode) -> Unit,
    onOpenWatch: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenSyncBackup: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsContent(
        state = state,
        watchAvailable = LocalWatchController.current?.isAvailable == true,
        onSearch = onSearch,
        onOpenArea = onOpenArea,
        onOpenWatch = onOpenWatch,
        onOpenAppearance = onOpenAppearance,
        onOpenDownloads = onOpenDownloads,
        onOpenNotifications = onOpenNotifications,
        onOpenSyncBackup = onOpenSyncBackup,
        onOpenAbout = onOpenAbout,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsContent(
    state: SettingsUiState,
    watchAvailable: Boolean,
    onSearch: () -> Unit,
    onOpenArea: (SpokenMode) -> Unit,
    onOpenWatch: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenSyncBackup: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().readableWidth()) {
        TopAppBar(
            title = { Text(stringResource(UiR.string.settings_title)) },
            actions = {
                IconButton(onClick = onSearch) {
                    Icon(painterResource(DesignR.drawable.ic_search), contentDescription = stringResource(R.string.settings_search))
                }
            },
        )
        if (state.isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth())

        val listState = rememberLazyListState()
        ScrollToTopEffect(listState)
        LazyColumn(Modifier.navigationBarsPadding(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            group("sections", UiR.string.settings_section_areas) {
                // Hidden areas (Appearance and sections) have no subpage.
                SpokenMode.entries.filter { it in state.areas }.forEach { area ->
                    row(area.name) {
                        ClickRow(
                            title = stringResource(areaTitle(area)),
                            value = when (area) {
                                SpokenMode.MUSIC -> musicSourcesStatus(state)
                                SpokenMode.PODCASTS -> pluralStringResource(
                                    R.plurals.settings_podcast_count,
                                    state.podcastFeedCount,
                                    state.podcastFeedCount,
                                )
                                SpokenMode.BOOKS -> bookSourcesStatus(state)
                            },
                            icon = areaIcon(area),
                            onClick = { onOpenArea(area) },
                        )
                    }
                }
                // Only with a paired watch that has EarLoft installed (Wear concept 5).
                if (watchAvailable) {
                    row("watch") {
                        ClickRow(
                            title = stringResource(R.string.settings_watch),
                            value = stringResource(R.string.settings_watch_open_summary),
                            icon = DesignR.drawable.ic_watch,
                            onClick = onOpenWatch,
                        )
                    }
                }
            }
            group("app", R.string.settings_section_app) {
                row("appearance") {
                    ClickRow(
                        title = stringResource(R.string.settings_appearance_sections),
                        value = stringResource(R.string.settings_status_value, stringResource(R.string.settings_theme), stringResource(state.themeMode.label)),
                        icon = DesignR.drawable.ic_palette,
                        onClick = onOpenAppearance,
                    )
                }
                row("downloads") {
                    ClickRow(
                        title = stringResource(R.string.settings_storage_downloads),
                        value = stringResource(R.string.settings_downloads_summary),
                        icon = DesignR.drawable.ic_download,
                        onClick = onOpenDownloads,
                    )
                }
                row("notifications") {
                    ClickRow(
                        title = stringResource(R.string.settings_notifications),
                        value = stringResource(R.string.settings_notifications_summary),
                        icon = DesignR.drawable.ic_notifications,
                        onClick = onOpenNotifications,
                    )
                }
                row("sync-backup") {
                    ClickRow(
                        title = stringResource(R.string.settings_sync_backup),
                        value = stringResource(R.string.settings_sync_backup_summary),
                        icon = DesignR.drawable.ic_cloud_sync,
                        onClick = onOpenSyncBackup,
                    )
                }
                // Next to "About", where many look for it; the link there stays.
                row("help") {
                    val browser = LocalUriHandler.current
                    val url = stringResource(R.string.about_help_url)
                    ClickRow(
                        title = stringResource(R.string.settings_help),
                        value = stringResource(R.string.settings_help_summary),
                        icon = DesignR.drawable.ic_help,
                        onClick = { browser.openUri(url) },
                    )
                }
                row("about") {
                    ClickRow(
                        title = stringResource(R.string.settings_about),
                        value = stringResource(R.string.settings_about_summary),
                        icon = DesignR.drawable.ic_info,
                        onClick = onOpenAbout,
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsContentPreview() {
    EarLoftTheme {
        SettingsContent(
            state = SettingsUiState(audiobookServerCount = 1),
            watchAvailable = true,
            onSearch = {},
            onOpenArea = {},
            onOpenWatch = {},
            onOpenAppearance = {},
            onOpenDownloads = {},
            onOpenNotifications = {},
            onOpenSyncBackup = {},
            onOpenAbout = {},
        )
    }
}
