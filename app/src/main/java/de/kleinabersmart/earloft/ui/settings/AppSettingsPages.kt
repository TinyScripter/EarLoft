package de.kleinabersmart.earloft.ui.settings

import de.kleinabersmart.earloft.core.ui.components.startOrHint
import androidx.core.net.toUri
import android.provider.Settings
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.components.launchOrHint
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.ui.settings.areaIcon
import de.kleinabersmart.earloft.core.ui.settings.areaSummary
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.ui.spoken.summary
import de.kleinabersmart.earloft.ui.theme.ThemeMode
import java.time.LocalDate

/** Settings → Appearance and sections: the look of the whole app and which areas it shows. */
@Composable
fun AppearanceSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingTheme by rememberSaveable { mutableStateOf(false) }

    SettingsPage(stringResource(R.string.settings_appearance_sections), onBack, modifier) {
        group("appearance", R.string.settings_section_appearance) {
            row("theme") {
                ClickRow(
                    title = stringResource(R.string.settings_theme),
                    value = stringResource(state.themeMode.label),
                    icon = DesignR.drawable.ic_contrast,
                    onClick = { choosingTheme = true },
                )
            }
            // Android keeps the language per app, from Android 13 on.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                row("language") {
                    val context = LocalContext.current
                    ClickRow(
                        title = stringResource(R.string.settings_language),
                        value = stringResource(R.string.settings_language_summary),
                        icon = DesignR.drawable.ic_language,
                        onClick = {
                            startOrHint(context) {
                                context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, "package:${context.packageName}".toUri()))
                            }
                        },
                    )
                }
            }
            // Material You only exists from Android 12 on; before that the app colors always apply.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                row("system-colors") {
                    SwitchRow(
                        title = stringResource(R.string.settings_system_colors),
                        summary = stringResource(R.string.settings_system_colors_summary),
                        icon = DesignR.drawable.ic_palette,
                        checked = state.systemColors,
                        onCheckedChange = viewModel::setSystemColors,
                    )
                }
            }
            // Off: the app colors as everywhere else, i.e. these when system colors are enabled.
            row("player-cover-colors") {
                SwitchRow(
                    title = stringResource(R.string.settings_player_cover_colors),
                    summary = stringResource(R.string.settings_player_cover_colors_summary),
                    icon = DesignR.drawable.ic_play,
                    checked = state.playerCoverColors,
                    onCheckedChange = viewModel::setPlayerCoverColors,
                )
            }
            row("always-nav") {
                SwitchRow(
                    title = stringResource(R.string.settings_always_navigation_bar),
                    summary = stringResource(R.string.settings_always_navigation_bar_summary),
                    icon = R.drawable.ic_nav_home,
                    checked = state.alwaysShowNavigationBar,
                    onCheckedChange = viewModel::setAlwaysShowNavigationBar,
                )
            }
            row("hide-mini-player") {
                SwitchRow(
                    title = stringResource(R.string.settings_hide_mini_player_on_scroll),
                    summary = stringResource(R.string.settings_hide_mini_player_on_scroll_summary),
                    icon = DesignR.drawable.ic_expand_more,
                    checked = state.hideMiniPlayerOnScroll,
                    onCheckedChange = viewModel::setHideMiniPlayerOnScroll,
                )
            }
            row("holiday-logos") {
                SwitchRow(
                    title = stringResource(R.string.settings_holiday_logos),
                    summary = stringResource(R.string.settings_holiday_logos_summary),
                    icon = DesignR.drawable.ic_auto_awesome,
                    checked = state.holidayLogos,
                    onCheckedChange = viewModel::setHolidayLogos,
                )
            }
        }

        // Show and hide areas; the last enabled one can't be disabled.
        group("areas", UiR.string.settings_section_areas) {
            SpokenMode.entries.forEach { area ->
                row(areaRowKey(area)) {
                    val enabled = area in state.areas
                    SwitchRow(
                        title = stringResource(areaTitle(area)),
                        summary = stringResource(areaSummary(area)),
                        icon = areaIcon(area),
                        checked = enabled,
                        onCheckedChange = { viewModel.setAreaEnabled(area, it) },
                        enabled = !enabled || state.areas.size > 1,
                    )
                }
            }
        }
        item(key = "areas-hint") {
            Text(
                stringResource(UiR.string.settings_areas_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
    }

    if (choosingTheme) {
        ChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = ThemeMode.entries,
            selected = state.themeMode,
            label = { stringResource(it.label) },
            onSelect = {
                viewModel.setThemeMode(it)
                choosingTheme = false
            },
            onDismiss = { choosingTheme = false },
        )
    }
}

/** Settings → Sync and backup: sync between devices, updating every source, and the backup file. */
@Composable
fun SyncBackupSettingsScreen(
    onBack: () -> Unit,
    onOpenDeviceSync: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
    backupViewModel: FullBackupViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val backupExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) backupViewModel.export(uri)
    }
    val importBackup = rememberFullBackupImport(backupViewModel)

    SettingsPage(stringResource(R.string.settings_sync_backup), onBack, modifier) {
        group("sync") {
            row("device-sync-open") {
                ClickRow(
                    title = stringResource(UiR.string.settings_device_sync),
                    value = stringResource(UiR.string.settings_device_sync_summary),
                    icon = DesignR.drawable.ic_cloud_sync,
                    onClick = onOpenDeviceSync,
                )
            }
            row("refresh-all") { RefreshRow(stringResource(R.string.settings_refresh_all), viewModel::refreshAll) }
        }

        group("backup", R.string.settings_section_backup) {
            row("backup-export") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_backup_export)) },
                    supportingContent = { Text(stringResource(R.string.settings_backup_export_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_description), contentDescription = null) },
                    modifier = Modifier.clickable { backupExportLauncher.launchOrHint("earloft-backup-${LocalDate.now()}.zip", context) },
                )
            }
            row("backup-import") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_backup_import)) },
                    supportingContent = { Text(stringResource(R.string.settings_backup_import_summary)) },
                    leadingContent = { Icon(painterResource(DesignR.drawable.ic_download), contentDescription = null) },
                    modifier = Modifier.clickable(onClick = importBackup),
                )
            }
        }
    }
}

/** Settings → Podcasts or Audiobooks → Playback → Sleep timer: one setting for both areas. */
@Composable
fun SleepTimerSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    SettingsPage(stringResource(R.string.sleep_timer_title), onBack, modifier) {
        group("sleep") {
            row("auto-sleep") {
                Column {
                    AutoSleepRows(state.autoSleepTimer, "shared", viewModel::setAutoSleepTimer)
                }
            }
            row("sleep-shake") {
                SwitchRow(
                    title = stringResource(R.string.settings_sleep_shake),
                    summary = stringResource(R.string.settings_sleep_shake_summary),
                    icon = DesignR.drawable.ic_bedtime,
                    checked = state.shakeToExtend,
                    onCheckedChange = viewModel::setShakeToExtend,
                )
            }
        }
    }
}

/** Key of the switch of [area] on the page of the appearance and the sections. */
fun areaRowKey(area: SpokenMode): String = "area-${area.name}"
