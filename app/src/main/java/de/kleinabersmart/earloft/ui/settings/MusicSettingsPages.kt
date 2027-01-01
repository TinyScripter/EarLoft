package de.kleinabersmart.earloft.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.download.DownloadSettings
import de.kleinabersmart.earloft.core.model.MobileStreamQuality
import de.kleinabersmart.earloft.core.model.ReplayGainMode
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.AddRow
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.ServerRow
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.ui.components.Slider
import de.kleinabersmart.earloft.ui.permission.audioProblem
import de.kleinabersmart.earloft.ui.permission.rememberAudioPermissionRequester
import de.kleinabersmart.earloft.ui.recap.RecapSwitchRow
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.ui.spoken.summary
import kotlin.math.roundToInt

/** Settings → Music → Sources: servers, music on this device, updating, and the online services that send names. */
@Composable
internal fun MusicSourcesSettings(
    onBack: () -> Unit,
    onAddServer: () -> Unit,
    onEditServer: (sourceId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingSyncInterval by rememberSaveable { mutableStateOf(false) }
    // Enable only with the permission; otherwise the permission page would come up again right away.
    val requestAudioPermission = rememberAudioPermissionRequester { granted ->
        if (granted) viewModel.setUseLocalMedia(true)
    }

    SettingsTopicPage(SpokenMode.MUSIC, SettingsTopic.SOURCES, onBack, modifier) {
        group("sources") {
            if (state.isFailed) {
                row("servers-failed") { LoadFailedHint() }
            } else if (!state.isLoading && state.servers.isEmpty()) {
                row("no-servers") { EmptyHint(stringResource(UiR.string.settings_no_servers)) }
            }
            state.servers.forEach { item ->
                row(item.server.sourceId) {
                    ServerRow(
                        item = item,
                        onEdit = { onEditServer(item.server.sourceId) },
                        onSyncNow = { viewModel.syncNow(item.server.sourceId) },
                        onEnabledChange = { viewModel.setServerEnabled(item.server.sourceId, it) },
                    )
                }
            }
            // As in the setup wizard and for Audiobookshelf: a row of the list.
            row("add") { AddRow(stringResource(UiR.string.settings_add_server), onAddServer) }
            // The music on this device after the servers, in the order of the setup wizard.
            row("local-media") {
                SwitchRow(
                    title = stringResource(R.string.settings_local_media),
                    summary = stringResource(R.string.settings_local_media_summary),
                    icon = DesignR.drawable.ic_music_note,
                    checked = state.useLocalMedia,
                    onCheckedChange = { enabled ->
                        if (enabled) requestAudioPermission() else viewModel.setUseLocalMedia(false)
                    },
                    problem = requestAudioPermission.audioProblem(),
                )
            }
        }

        group("refresh", R.string.settings_section_refresh) {
            row("sync-interval") {
                ClickRow(
                    title = stringResource(R.string.settings_music_sync_interval),
                    value = syncIntervalLabel(state.syncIntervalDays),
                    icon = DesignR.drawable.ic_sync,
                    onClick = { choosingSyncInterval = true },
                )
            }
            row("refresh-music") { RefreshRow(stringResource(R.string.settings_refresh_music), viewModel::refreshMusic) }
        }

        // What sends names to internet services: images and lyrics.
        group("online", R.string.settings_section_online) {
            row("artist-images") {
                SwitchRow(
                    title = stringResource(R.string.settings_artist_images),
                    summary = stringResource(R.string.settings_artist_images_summary),
                    icon = DesignR.drawable.ic_person,
                    checked = state.artistImages,
                    onCheckedChange = viewModel::setArtistImages,
                )
            }
            row("album-covers") {
                SwitchRow(
                    title = stringResource(R.string.settings_album_covers),
                    summary = stringResource(R.string.settings_album_covers_summary),
                    icon = DesignR.drawable.ic_music_note,
                    checked = state.albumCovers,
                    onCheckedChange = viewModel::setAlbumCovers,
                )
            }
            row("online-lyrics") {
                SwitchRow(
                    title = stringResource(R.string.settings_online_lyrics),
                    summary = stringResource(R.string.settings_online_lyrics_summary),
                    icon = DesignR.drawable.ic_lyrics,
                    checked = state.onlineLyrics,
                    onCheckedChange = viewModel::setOnlineLyrics,
                )
            }
        }
    }

    if (choosingSyncInterval) {
        ChoiceDialog(
            title = stringResource(R.string.settings_music_sync_interval),
            options = LibrarySettings.SYNC_DAY_CHOICES,
            selected = state.syncIntervalDays,
            label = { syncIntervalLabel(it) },
            onSelect = {
                viewModel.setSyncIntervalDays(it)
                choosingSyncInterval = false
            },
            onDismiss = { choosingSyncInterval = false },
        )
    }
}

/** Settings → Music → Playback: volume, what follows, and reporting plays. */
@Composable
internal fun MusicPlaybackSettings(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingReplayGain by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.MUSIC, SettingsTopic.PLAYBACK, onBack, modifier) {
        group("playback") {
            row("replay-gain") {
                ClickRow(
                    title = stringResource(R.string.settings_replay_gain),
                    value = stringResource(state.replayGainMode.label),
                    icon = DesignR.drawable.ic_volume_up,
                    onClick = { choosingReplayGain = true },
                )
            }
            row("pre-amp") {
                PreAmpRow(
                    preAmpDb = state.preAmpDb,
                    enabled = state.replayGainMode != ReplayGainMode.OFF,
                    onPreAmpChange = viewModel::setPreAmpDb,
                )
            }
            row("endless-mix") {
                SwitchRow(
                    title = stringResource(R.string.settings_endless_mix),
                    summary = stringResource(R.string.settings_endless_mix_summary),
                    icon = DesignR.drawable.ic_auto_awesome,
                    checked = state.endlessMix,
                    onCheckedChange = viewModel::setEndlessMix,
                )
            }
            row("smart-shuffle") {
                SwitchRow(
                    title = stringResource(R.string.settings_smart_shuffle),
                    summary = stringResource(R.string.settings_smart_shuffle_summary),
                    icon = DesignR.drawable.ic_shuffle,
                    checked = state.smartShuffle,
                    onCheckedChange = viewModel::setSmartShuffle,
                )
            }
            row("scrobble") {
                SwitchRow(
                    title = stringResource(R.string.settings_scrobble),
                    summary = stringResource(R.string.settings_scrobble_summary),
                    icon = DesignR.drawable.ic_cloud,
                    checked = state.scrobble,
                    onCheckedChange = viewModel::setScrobble,
                )
            }
        }
    }

    if (choosingReplayGain) {
        ChoiceDialog(
            title = stringResource(R.string.settings_replay_gain),
            options = ReplayGainMode.entries,
            selected = state.replayGainMode,
            label = { stringResource(it.label) },
            summary = { if (it == ReplayGainMode.AUTO) stringResource(R.string.replay_gain_auto_summary) else null },
            onSelect = {
                viewModel.setReplayGainMode(it)
                choosingReplayGain = false
            },
            onDismiss = { choosingReplayGain = false },
        )
    }
}

/** Settings → Music → Appearance: Home and Library, the players and the year review. */
@Composable
internal fun MusicAppearanceSettings(
    onBack: () -> Unit,
    onCustomize: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingSeekBar by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.MUSIC, SettingsTopic.APPEARANCE, onBack, modifier) {
        group("appearance") {
            row("customize") { CustomizeRow(onCustomize) }
            row("seek-bar") {
                ClickRow(
                    title = stringResource(R.string.settings_seek_bar),
                    value = stringResource(state.seekBarStyle.label),
                    icon = DesignR.drawable.ic_equalizer,
                    onClick = { choosingSeekBar = true },
                )
            }
            row("mini-player-lyrics") {
                SwitchRow(
                    title = stringResource(R.string.settings_mini_player_lyrics),
                    summary = stringResource(R.string.settings_mini_player_lyrics_summary),
                    icon = DesignR.drawable.ic_lyrics,
                    checked = state.miniPlayerLyrics,
                    onCheckedChange = viewModel::setMiniPlayerLyrics,
                )
            }
            row("recap") { RecapSwitchRow(SpokenMode.MUSIC) }
        }
    }

    if (choosingSeekBar) {
        ChoiceDialog(
            title = stringResource(R.string.settings_seek_bar),
            options = SeekBarStyle.entries,
            selected = state.seekBarStyle,
            label = { stringResource(it.label) },
            description = stringResource(R.string.settings_seek_bar_description),
            onSelect = {
                viewModel.setSeekBarStyle(it)
                choosingSeekBar = false
            },
            onDismiss = { choosingSeekBar = false },
        )
    }
}

/** Settings → Music → Downloads and mobile data. */
@Composable
internal fun MusicDownloadSettings(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val mobileData = rememberHasMobileData()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var choosingMobileQuality by rememberSaveable { mutableStateOf(false) }
    var choosingAutoAlbums by rememberSaveable { mutableStateOf<AutoAlbums?>(null) }
    var choosingMusicLimit by rememberSaveable { mutableStateOf(false) }

    SettingsTopicPage(SpokenMode.MUSIC, SettingsTopic.DOWNLOADS, onBack, modifier) {
        // Without mobile data the group has no rows and is left out.
        group("mobile", R.string.settings_section_mobile_data) {
            // Applies to music; podcasts and books have their own switch. What is stored is the opposite ("Wi-Fi only").
            if (mobileData) row("music-mobile") {
                SwitchRow(
                    title = stringResource(R.string.settings_music_mobile),
                    summary = stringResource(R.string.settings_music_mobile_summary),
                    icon = DesignR.drawable.ic_signal_cellular,
                    checked = !state.downloadWifiOnly,
                    onCheckedChange = { viewModel.setDownloadWifiOnly(!it) },
                )
            }
            if (mobileData) row("mobile-quality") {
                ClickRow(
                    title = stringResource(UiR.string.settings_mobile_stream_quality),
                    value = stringResource(state.mobileStreamQuality.label),
                    icon = DesignR.drawable.ic_signal_cellular,
                    onClick = { choosingMobileQuality = true },
                )
            }
            // Without the switch, dynamic playlists only show songs on the device while on mobile data (decision E4).
            if (mobileData) row("smart-playlists-mobile") {
                SwitchRow(
                    title = stringResource(R.string.settings_smart_playlists_mobile),
                    summary = stringResource(R.string.settings_smart_playlists_mobile_summary),
                    icon = DesignR.drawable.ic_auto_awesome,
                    checked = state.smartPlaylistsOverMobileData,
                    onCheckedChange = viewModel::setSmartPlaylistsOverMobileData,
                )
            }
        }

        group("auto", R.string.settings_section_auto_downloads) {
            row("auto-favorites") {
                SwitchRow(
                    title = stringResource(R.string.settings_auto_download_favorites),
                    summary = stringResource(R.string.settings_auto_download_favorites_summary),
                    icon = DesignR.drawable.ic_favorite,
                    checked = state.autoDownloadFavorites,
                    onCheckedChange = viewModel::setAutoDownloadFavorites,
                )
            }
            // Belongs to the favorites auto-download and only has an effect with it.
            row("auto-favorite-artists") {
                SwitchRow(
                    title = stringResource(R.string.settings_auto_download_favorite_artists),
                    summary = stringResource(R.string.settings_auto_download_favorite_artists_summary),
                    icon = DesignR.drawable.ic_person,
                    checked = state.autoDownloadFavoriteArtists,
                    onCheckedChange = viewModel::setAutoDownloadFavoriteArtists,
                    enabled = state.autoDownloadFavorites,
                )
            }
            row("auto-newest-albums") {
                ClickRow(
                    title = stringResource(R.string.settings_auto_download_newest_albums),
                    value = autoAlbumsLabel(state.autoDownloadNewestAlbums),
                    icon = DesignR.drawable.ic_download,
                    onClick = { choosingAutoAlbums = AutoAlbums.NEWEST },
                )
            }
            row("auto-most-played-albums") {
                ClickRow(
                    title = stringResource(R.string.settings_auto_download_most_played_albums),
                    value = autoAlbumsLabel(state.autoDownloadMostPlayedAlbums),
                    icon = DesignR.drawable.ic_replay,
                    onClick = { choosingAutoAlbums = AutoAlbums.MOST_PLAYED },
                )
            }
        }

        group("storage", R.string.settings_section_storage) {
            row("music-limit") {
                ClickRow(
                    title = stringResource(R.string.settings_music_limit),
                    value = podcastEpisodeLimitLabel(state.musicLimitGb),
                    icon = DesignR.drawable.ic_download_done,
                    onClick = { choosingMusicLimit = true },
                )
            }
        }
    }

    choosingAutoAlbums?.let { rule ->
        val current = if (rule == AutoAlbums.NEWEST) state.autoDownloadNewestAlbums else state.autoDownloadMostPlayedAlbums
        val choose: (Int) -> Unit = {
            if (rule == AutoAlbums.NEWEST) viewModel.setAutoDownloadNewestAlbums(it) else viewModel.setAutoDownloadMostPlayedAlbums(it)
            choosingAutoAlbums = null
        }
        ChoiceDialog(
            title = stringResource(rule.title),
            // A custom number appears as a separate row so the selection stays visible.
            options = (DownloadSettings.AUTO_ALBUM_CHOICES + current).distinct().sorted(),
            selected = current,
            label = { autoAlbumsLabel(it) },
            description = stringResource(rule.summary),
            onSelect = choose,
            onDismiss = { choosingAutoAlbums = null },
            footer = { CustomAlbumCount(initial = current, onApply = choose) },
        )
    }

    if (choosingMusicLimit) {
        ChoiceDialog(
            title = stringResource(R.string.settings_music_limit),
            options = PodcastSettings.EPISODE_LIMIT_CHOICES_GB,
            selected = state.musicLimitGb,
            label = { podcastEpisodeLimitLabel(it) },
            description = stringResource(R.string.settings_music_limit_summary),
            onSelect = {
                viewModel.setMusicLimitGb(it)
                choosingMusicLimit = false
            },
            onDismiss = { choosingMusicLimit = false },
        )
    }

    if (choosingMobileQuality) {
        ChoiceDialog(
            title = stringResource(UiR.string.settings_mobile_stream_quality),
            options = MobileStreamQuality.entries,
            selected = state.mobileStreamQuality,
            label = { stringResource(it.label) },
            summary = { if (it == MobileStreamQuality.ORIGINAL) null else stringResource(UiR.string.stream_quality_transcoded_summary) },
            onSelect = {
                viewModel.setMobileStreamQuality(it)
                choosingMobileQuality = false
            },
            onDismiss = { choosingMobileQuality = false },
        )
    }
}

/** The two automatic options for albums in the download settings. */
private enum class AutoAlbums(val title: Int, val summary: Int) {
    NEWEST(R.string.settings_auto_download_newest_albums, R.string.settings_auto_download_newest_albums_summary),
    MOST_PLAYED(R.string.settings_auto_download_most_played_albums, R.string.settings_auto_download_most_played_albums_summary),
}

/** Custom number of albums via slider, like the custom duration of the sleep timer. */
@Composable
private fun CustomAlbumCount(initial: Int, onApply: (Int) -> Unit) {
    val step = DownloadSettings.AUTO_ALBUM_STEP
    val max = DownloadSettings.AUTO_ALBUM_MAX
    var count by remember { mutableFloatStateOf((if (initial > 0) initial else CUSTOM_ALBUMS_DEFAULT).coerceIn(step, max).toFloat()) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(stringResource(R.string.settings_auto_download_albums_custom), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val shown = pluralStringResource(R.plurals.album_count, count.roundToInt(), count.roundToInt())
            Slider(
                value = count,
                // Snap to whole steps (the slider returns intermediate values).
                onValueChange = { count = (it / step).roundToInt() * step.toFloat() },
                valueRange = step.toFloat()..max.toFloat(),
                steps = max / step - 2,
                // TalkBack reads the number of albums, not a percentage (review2 J97).
                modifier = Modifier.weight(1f).semantics { stateDescription = shown },
            )
            Text(shown)
        }
        Button(onClick = { onApply(count.roundToInt()) }, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.settings_auto_download_albums_apply))
        }
    }
}

private const val CUSTOM_ALBUMS_DEFAULT = 20

@Composable
private fun autoAlbumsLabel(count: Int): String =
    if (count == 0) stringResource(R.string.settings_auto_download_albums_off) else pluralStringResource(R.plurals.album_count, count, count)
