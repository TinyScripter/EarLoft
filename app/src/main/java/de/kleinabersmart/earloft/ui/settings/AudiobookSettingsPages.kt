package de.kleinabersmart.earloft.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.spoken.BookButtons
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.AddRow
import de.kleinabersmart.earloft.core.ui.components.DestructiveTextButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.components.launchOrHint
import de.kleinabersmart.earloft.core.ui.settings.AbsServerRow
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.ui.settings.WebDavBookRow
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.core.ui.spoken.AudiobookshelfViewModel
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBooksViewModel
import de.kleinabersmart.earloft.core.ui.valueOrNull
import de.kleinabersmart.earloft.ui.permission.audioProblem
import de.kleinabersmart.earloft.ui.permission.rememberAudioPermissionRequester
import de.kleinabersmart.earloft.ui.recap.RecapSwitchRow
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.ui.spoken.summary

/**
 * Settings → Audiobooks → Sources: servers, books on the device including folder access, ARD Sounds, updating (deliberately
 * without an interval) and author images from the internet.
 */
@Composable
internal fun BookSourcesSettings(
    onBack: () -> Unit,
    onAddServer: () -> Unit,
    onEditServer: (serverId: String) -> Unit,
    onAddWebDav: () -> Unit,
    onEditWebDav: (serverId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val absViewModel: AudiobookshelfViewModel = hiltViewModel()
    val absServers by absViewModel.list.collectAsStateWithLifecycle()
    val absWithoutKey by absViewModel.withoutKey.collectAsStateWithLifecycle()
    val absFailures by absViewModel.failures.collectAsStateWithLifecycle()
    val webDavViewModel: WebDavBooksViewModel = hiltViewModel()
    val webDavShares by webDavViewModel.items.collectAsStateWithLifecycle()
    // Enable only with the permission, otherwise the switch would stay on and nothing would appear.
    val requestAudioPermission = rememberAudioPermissionRequester { granted ->
        if (granted) viewModel.setUseLocalBooks(true)
    }
    // Access to the "Audiobooks" folder for covers and texts of the book folders (books_improvements M7).
    val pickBookFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        tree?.let(viewModel::shareLocalBooksFolder)
    }
    val snackbars = LocalSnackbars.current
    val folderRejectedText = stringResource(R.string.settings_local_books_folder_wrong)
    LaunchedEffect(Unit) { viewModel.folderRejected.collect { snackbars.show(folderRejectedText, SnackbarDuration.Long) } }

    SettingsTopicPage(SpokenMode.BOOKS, SettingsTopic.SOURCES, onBack, modifier) {
        group("sources") {
            // One row per server like the music servers, then "Add" as a row.
            // One row per server like the music servers, then "Add" as a row.
            if (absServers == LoadState.Failed) row("abs-failed") { LoadFailedHint() }
            if (absServers is LoadState.Ready && absServers.valueOrNull.isNullOrEmpty()) {
                row("abs-none") { EmptyHint(stringResource(UiR.string.spoken_abs_none)) }
            }
            absServers.valueOrNull.orEmpty().forEach { server ->
                row("abs-${server.serverId}") {
                    AbsServerRow(
                        server = server,
                        keyLost = server.serverId in absWithoutKey,
                        failure = absFailures[server.serverId],
                        onEdit = { onEditServer(server.serverId) },
                        onSyncNow = { absViewModel.syncNow(server.serverId) },
                        onEnabledChange = { absViewModel.setEnabled(server.serverId, it) },
                        onLibraryShown = { libraryId, shown -> absViewModel.setLibraryShown(server.serverId, libraryId, shown) },
                    )
                }
            }
            row("abs-add") { AddRow(stringResource(UiR.string.spoken_abs_add), onAddServer) }
            // WebDAV shares with audiobooks (`datasource_webdav_plex.md` 5.6), like the servers above.
            webDavShares.forEach { item ->
                row("webdav-${item.serverId}") {
                    WebDavBookRow(
                        item = item,
                        onEdit = { onEditWebDav(item.serverId) },
                        onSyncNow = { webDavViewModel.syncNow(item.serverId) },
                        onEnabledChange = { webDavViewModel.setEnabled(item.serverId, it) },
                    )
                }
            }
            row("webdav-add") { AddRow(stringResource(UiR.string.webdav_books_add), onAddWebDav) }
            // Books on this device after the servers, in the order of the setup wizard.
            row("local-books") {
                SwitchRow(
                    title = stringResource(R.string.settings_local_books),
                    summary = stringResource(R.string.settings_local_books_summary),
                    icon = DesignR.drawable.ic_book,
                    checked = state.useLocalBooks,
                    onCheckedChange = { enabled ->
                        if (enabled) requestAudioPermission() else viewModel.setUseLocalBooks(false)
                    },
                    problem = requestAudioPermission.audioProblem(),
                )
            }
            if (state.useLocalBooks) {
                row("local-books-folder") {
                    SwitchRow(
                        title = stringResource(R.string.settings_local_books_folder),
                        summary = stringResource(R.string.settings_local_books_folder_summary),
                        icon = DesignR.drawable.ic_folder,
                        checked = state.localBooksFolderShared,
                        onCheckedChange = { share ->
                            if (share) pickBookFolder.launchOrHint(viewModel.localBooksFolderStart, context) else viewModel.unshareLocalBooksFolder()
                        },
                    )
                }
            }
            row("ard-sounds-books") {
                SwitchRow(
                    title = stringResource(R.string.directory_ard_sounds),
                    summary = stringResource(R.string.settings_ard_sounds_books_summary),
                    icon = DesignR.drawable.ic_cloud,
                    checked = state.ardSoundsBooks,
                    onCheckedChange = viewModel::setArdSoundsBooks,
                )
            }
        }

        group("refresh", R.string.settings_section_refresh) {
            row("refresh-audiobooks") { RefreshRow(stringResource(R.string.settings_refresh_audiobooks), viewModel::refreshAudiobooks) }
        }

        group("online", R.string.settings_section_online) {
            row("author-images") {
                SwitchRow(
                    title = stringResource(R.string.settings_author_images),
                    summary = stringResource(R.string.settings_author_images_summary),
                    icon = DesignR.drawable.ic_book,
                    checked = state.authorImages,
                    onCheckedChange = viewModel::setAuthorImages,
                )
            }
        }
    }
}

/** Settings → Audiobooks → Playback. */
@Composable
internal fun BookPlaybackSettings(
    onBack: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingBookButtons by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.BOOKS, SettingsTopic.PLAYBACK, onBack, modifier) {
        group("playback") {
            row("book-effects") {
                Column {
                    EffectRows(state.bookEffects, "book", viewModel::setBookEffects)
                }
            }
            row("sleep-timer") { SleepTimerRow(state.autoSleepTimer, onOpenSleepTimer) }
        }

        group("skip", R.string.settings_section_skip) {
            row("book-seek") {
                Column {
                    SeekRows(state.bookSeek, "book", viewModel::setBookSeek)
                }
            }
            row("book-buttons") {
                ClickRow(
                    title = stringResource(R.string.settings_book_buttons),
                    value = bookButtonsLabel(state.bookButtons, state.bookSeek),
                    icon = DesignR.drawable.ic_skip_next,
                    onClick = { choosingBookButtons = true },
                )
            }
        }

        group("resume", R.string.settings_section_resume) {
            row("book-resume") {
                Column {
                    ResumeRows(state.bookResume, DesignR.drawable.ic_book, "book", viewModel::setBookResume)
                }
            }
            row("chapter-restart") {
                SwitchRow(
                    title = stringResource(R.string.settings_chapter_restart),
                    summary = stringResource(R.string.settings_chapter_restart_summary),
                    icon = DesignR.drawable.ic_book,
                    checked = state.restartChapter,
                    onCheckedChange = viewModel::setRestartChapter,
                )
            }
        }
    }

    if (choosingBookButtons) {
        ChoiceDialog(
            title = stringResource(R.string.settings_book_buttons),
            options = BookButtons.entries,
            selected = state.bookButtons,
            label = { bookButtonsLabel(it, state.bookSeek) },
            description = stringResource(R.string.settings_book_buttons_summary),
            onSelect = {
                viewModel.setBookButtons(it)
                choosingBookButtons = false
            },
            onDismiss = { choosingBookButtons = false },
        )
    }
}

/** Settings → Audiobooks → Appearance: Home and Library and the year review. */
@Composable
internal fun BookAppearanceSettings(onBack: () -> Unit, onCustomize: () -> Unit, modifier: Modifier = Modifier) {
    SettingsTopicPage(SpokenMode.BOOKS, SettingsTopic.APPEARANCE, onBack, modifier) {
        group("appearance") {
            row("customize") { CustomizeRow(onCustomize) }
            row("recap") { RecapSwitchRow(SpokenMode.BOOKS) }
        }
    }
}

/** Settings → Audiobooks → Downloads and mobile data. */
@Composable
internal fun BookDownloadSettings(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val mobileData = rememberHasMobileData()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingBookDelete by rememberSaveable { mutableStateOf(false) }
    var choosingBookLimit by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.BOOKS, SettingsTopic.DOWNLOADS, onBack, modifier) {
        // Without mobile data the group has no rows and is left out.
        group("mobile", R.string.settings_section_mobile_data) {
            if (mobileData) row("book-mobile") {
                SwitchRow(
                    title = stringResource(R.string.settings_book_mobile),
                    summary = stringResource(R.string.settings_book_mobile_summary),
                    icon = DesignR.drawable.ic_signal_cellular,
                    checked = state.bookMobileData,
                    onCheckedChange = viewModel::setBookMobileData,
                )
            }
            if (mobileData) row("ask-mobile-stream") { AskMobileStreamRow(state.askBeforeMobileStreaming, viewModel::setAskBeforeMobileStreaming) }
        }

        group("auto", R.string.settings_section_auto_downloads) {
            row("book-auto-started") {
                SwitchRow(
                    title = stringResource(R.string.settings_book_auto_started),
                    summary = stringResource(R.string.settings_book_auto_started_summary),
                    icon = DesignR.drawable.ic_download,
                    checked = state.bookAutoStarted,
                    onCheckedChange = viewModel::setBookAutoStarted,
                )
            }
            row("book-auto-next") {
                SwitchRow(
                    title = stringResource(R.string.settings_book_auto_next),
                    summary = stringResource(R.string.settings_book_auto_next_summary),
                    icon = DesignR.drawable.ic_download,
                    checked = state.bookAutoNextInSeries,
                    onCheckedChange = viewModel::setBookAutoNextInSeries,
                )
            }
            if (state.ardSoundsBooks) {
                row("book-load-expiring") {
                    SwitchRow(
                        title = stringResource(R.string.settings_book_load_expiring),
                        summary = stringResource(R.string.settings_book_load_expiring_summary),
                        icon = DesignR.drawable.ic_download,
                        checked = state.bookLoadExpiring,
                        onCheckedChange = viewModel::setBookLoadExpiring,
                    )
                }
            }
        }

        group("storage", R.string.settings_section_storage) {
            row("book-delete-finished") {
                ClickRow(
                    title = stringResource(R.string.settings_book_delete_finished),
                    value = podcastDeleteHeardLabel(state.bookDeleteFinishedDays),
                    icon = DesignR.drawable.ic_delete,
                    onClick = { choosingBookDelete = true },
                )
            }
            row("book-limit") {
                ClickRow(
                    title = stringResource(R.string.settings_book_limit),
                    value = podcastEpisodeLimitLabel(state.bookLimitGb),
                    icon = DesignR.drawable.ic_download_done,
                    onClick = { choosingBookLimit = true },
                )
            }
        }
    }

    if (choosingBookDelete) {
        ChoiceDialog(
            title = stringResource(R.string.settings_book_delete_finished),
            options = PodcastSettings.DELETE_HEARD_CHOICES,
            selected = state.bookDeleteFinishedDays,
            label = { podcastDeleteHeardLabel(it) },
            onSelect = {
                viewModel.setBookDeleteFinishedDays(it)
                choosingBookDelete = false
            },
            onDismiss = { choosingBookDelete = false },
        )
    }

    if (choosingBookLimit) {
        ChoiceDialog(
            title = stringResource(R.string.settings_book_limit),
            options = PodcastSettings.EPISODE_LIMIT_CHOICES_GB,
            selected = state.bookLimitGb,
            label = { podcastEpisodeLimitLabel(it) },
            description = stringResource(R.string.settings_book_limit_summary),
            onSelect = {
                viewModel.setBookLimitGb(it)
                choosingBookLimit = false
            },
            onDismiss = { choosingBookLimit = false },
        )
    }
}

/** Resetting the counted book statistics, on the overview of the audiobooks: a page of its own would hold only this row. */
@Composable
internal fun BookStatsResetRow(viewModel: SettingsViewModel) {
    var confirmingBookStatsReset by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.settings_book_stats_reset)) },
        supportingContent = { Text(stringResource(R.string.settings_book_stats_reset_summary)) },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null) },
        modifier = Modifier.clickable { confirmingBookStatsReset = true },
    )

    if (confirmingBookStatsReset) {
        AlertDialog(
            onDismissRequest = { confirmingBookStatsReset = false },
            title = { Text(stringResource(R.string.settings_stats_reset_title)) },
            text = {
                val synced by viewModel.statsSynced.collectAsStateWithLifecycle()
                Text(
                    stringResource(R.string.settings_book_stats_reset_message) +
                        if (synced) " " + stringResource(R.string.settings_book_stats_reset_synced) else "",
                )
            },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    viewModel.resetBookStats()
                    confirmingBookStatsReset = false
                }) { Text(stringResource(R.string.settings_stats_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingBookStatsReset = false }) { Text(stringResource(UiR.string.action_cancel)) }
            },
        )
    }
}

/** "Skip (−10 s / +30 s)" or "Previous and next chapter". */
@Composable
private fun bookButtonsLabel(buttons: BookButtons, seek: SeekSteps): String = when (buttons) {
    // Steps of a minute read "1 min" as in the rows of the steps themselves (review2 J66).
    BookButtons.SEEK -> stringResource(R.string.settings_book_buttons_seek, resumeSecondsLabel(seek.backSeconds), resumeSecondsLabel(seek.forwardSeconds))
    BookButtons.CHAPTERS -> stringResource(R.string.settings_book_buttons_chapters)
}
