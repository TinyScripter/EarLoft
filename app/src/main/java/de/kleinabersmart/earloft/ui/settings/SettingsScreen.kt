package de.kleinabersmart.earloft.ui.settings

import de.kleinabersmart.earloft.ui.components.ScrollToTopEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.ui.components.LocalWatchController
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.group

/**
 * Settings overview: General, Music, Podcasts, Books, Watch (only with a paired watch), About.
 * Each entry opens a subpage and shows a one-line status.
 */
@Composable
fun SettingsScreen(
    onOpenGeneral: () -> Unit,
    onOpenMusic: () -> Unit,
    onOpenPodcasts: () -> Unit,
    onOpenAudiobooks: () -> Unit,
    onOpenWatch: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsContent(
        state = state,
        watchAvailable = LocalWatchController.current?.isAvailable == true,
        onOpenGeneral = onOpenGeneral,
        onOpenMusic = onOpenMusic,
        onOpenPodcasts = onOpenPodcasts,
        onOpenAudiobooks = onOpenAudiobooks,
        onOpenWatch = onOpenWatch,
        onOpenAbout = onOpenAbout,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsContent(
    state: SettingsUiState,
    watchAvailable: Boolean,
    onOpenGeneral: () -> Unit,
    onOpenMusic: () -> Unit,
    onOpenPodcasts: () -> Unit,
    onOpenAudiobooks: () -> Unit,
    onOpenWatch: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().readableWidth()) {
        TopAppBar(title = { Text(stringResource(UiR.string.settings_title)) })
        if (state.isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth())

        val listState = rememberLazyListState()
        ScrollToTopEffect(listState)
        LazyColumn(Modifier.navigationBarsPadding(), state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
            group("sections") {
                row("general") {
                    NavRow(
                        title = stringResource(UiR.string.settings_general),
                        summary = stringResource(R.string.settings_general_summary),
                        icon = DesignR.drawable.ic_settings,
                        onClick = onOpenGeneral,
                    )
                }
                // Hidden areas (General → Areas) have no subpage.
                if (SpokenMode.MUSIC in state.areas) row("music") {
                    val servers = pluralStringResource(R.plurals.settings_server_count, state.servers.size, state.servers.size)
                    NavRow(
                        title = stringResource(UiR.string.settings_music),
                        summary = if (state.useLocalMedia) {
                            stringResource(R.string.settings_music_summary_local, servers)
                        } else {
                            servers
                        },
                        icon = DesignR.drawable.ic_music_note,
                        onClick = onOpenMusic,
                    )
                }
                if (SpokenMode.PODCASTS in state.areas) row("podcasts") {
                    NavRow(
                        title = stringResource(UiR.string.settings_podcasts),
                        summary = pluralStringResource(
                            R.plurals.settings_podcast_count,
                            state.podcastFeedCount,
                            state.podcastFeedCount,
                        ),
                        icon = DesignR.drawable.ic_playlist_play,
                        onClick = onOpenPodcasts,
                    )
                }
                if (SpokenMode.BOOKS in state.areas) row("audiobooks") {
                    // Like music: servers, books on the device and ARD Sounds, as far as they are used (review2 Z16).
                    val parts = listOfNotNull(
                        pluralStringResource(R.plurals.settings_server_count, state.audiobookServerCount, state.audiobookServerCount)
                            .takeIf { state.audiobookServerCount > 0 || !state.useLocalBooks && !state.ardSoundsBooks },
                        stringResource(R.string.settings_books_on_device).takeIf { state.useLocalBooks },
                        stringResource(R.string.directory_ard_sounds).takeIf { state.ardSoundsBooks },
                    )
                    val joined = stringResource(R.string.summary_joined)
                    NavRow(
                        title = stringResource(UiR.string.settings_audiobooks),
                        // A part in the middle is lowercase ("1 server · books on this device"); alone it starts the line.
                        summary = parts.reduce { summary, part -> joined.format(summary, part) }.replaceFirstChar { it.titlecase() },
                        icon = DesignR.drawable.ic_book,
                        onClick = onOpenAudiobooks,
                    )
                }
                // Only with a paired watch that has EarLoft installed (Wear concept 5).
                if (watchAvailable) {
                    row("watch") {
                        NavRow(
                            title = stringResource(R.string.settings_watch),
                            summary = stringResource(R.string.settings_watch_open_summary),
                            icon = DesignR.drawable.ic_watch,
                            onClick = onOpenWatch,
                        )
                    }
                }
                row("about") {
                    NavRow(
                        title = stringResource(R.string.settings_about),
                        summary = stringResource(R.string.settings_about_summary),
                        icon = DesignR.drawable.ic_info,
                        onClick = onOpenAbout,
                    )
                }
            }
        }
    }
}

@Composable
private fun NavRow(title: String, summary: String, icon: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Preview(showBackground = true)
@Composable
private fun SettingsContentPreview() {
    EarLoftTheme {
        SettingsContent(
            state = SettingsUiState(audiobookServerCount = 1),
            watchAvailable = true,
            onOpenGeneral = {},
            onOpenMusic = {},
            onOpenPodcasts = {},
            onOpenAudiobooks = {},
            onOpenWatch = {},
            onOpenAbout = {},
        )
    }
}
