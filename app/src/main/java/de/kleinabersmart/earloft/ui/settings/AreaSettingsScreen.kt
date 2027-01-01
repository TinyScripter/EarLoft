package de.kleinabersmart.earloft.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.model.AutoSleepTimer
import de.kleinabersmart.earloft.core.model.SpokenEffects
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.ui.spoken.PodcastArt
import de.kleinabersmart.earloft.ui.spoken.feedProblemText
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/** The subpages of an area, in the same order for all of them. Part of a saved route: don't rename the entries. */
enum class SettingsTopic(@param:StringRes val title: Int, val icon: Int) {
    SOURCES(R.string.settings_section_sources, DesignR.drawable.ic_cloud),
    PLAYBACK(R.string.settings_playback, DesignR.drawable.ic_play),
    APPEARANCE(R.string.settings_section_appearance, DesignR.drawable.ic_palette),
    DOWNLOADS(R.string.settings_downloads_mobile, DesignR.drawable.ic_download),
    DATA(R.string.settings_data, DesignR.drawable.ic_description),
}

/** The subpages [area] has; what audiobooks would have under "Data" is a single row and sits on the overview. */
fun settingsTopics(area: SpokenMode): List<SettingsTopic> =
    if (area == SpokenMode.PODCASTS) SettingsTopic.entries else SettingsTopic.entries - SettingsTopic.DATA

/** Without mobile data (most tablets) the page only holds the downloads. */
@StringRes
internal fun SettingsTopic.titleFor(mobileData: Boolean): Int =
    if (this == SettingsTopic.DOWNLOADS && !mobileData) R.string.nav_downloads else title

/**
 * Settings of an area: one row per subpage with what is set there. Podcasts list the subscriptions whose sync fails at the very
 * top; a tap opens their page ([onOpenFeed]).
 */
@Composable
fun AreaSettingsScreen(
    area: SpokenMode,
    onBack: () -> Unit,
    onOpenTopic: (SettingsTopic) -> Unit,
    onOpenFeed: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val mobileData = rememberHasMobileData()
    val state by viewModel.state.collectAsStateWithLifecycle()

    SettingsPage(stringResource(areaTitle(area)), onBack, modifier) {
        if (area == SpokenMode.PODCASTS && state.problemPodcasts.isNotEmpty()) feedProblems(state, onOpenFeed)
        group("topics") {
            settingsTopics(area).forEach { topic ->
                row(topic.name) {
                    ClickRow(
                        title = stringResource(topic.titleFor(mobileData)),
                        value = topicStatus(area, topic, state),
                        icon = topic.icon,
                        onClick = { onOpenTopic(topic) },
                    )
                }
            }
        }
        if (area == SpokenMode.BOOKS) {
            group("stats", R.string.settings_section_stats) {
                row("stats-reset") { BookStatsResetRow(viewModel) }
            }
        }
    }
}

private fun LazyListScope.feedProblems(state: SettingsUiState, onOpenFeed: (String) -> Unit) {
    val count = state.problemPodcasts.size
    group("feed-problems", { stringResource(R.string.settings_section_feed_problems, count) }) {
        state.problemPodcasts.forEach { feed ->
            row("problem-${feed.id}") {
                ListItem(
                    headlineContent = { Text(feed.title) },
                    supportingContent = { Text(feedProblemText(feed), color = MaterialTheme.colorScheme.error) },
                    leadingContent = { PodcastArt(feed.imageUrl, Modifier.size(40.dp)) },
                    modifier = Modifier.clickable { onOpenFeed(feed.id) },
                )
            }
        }
    }
}

/** Frame of a subpage: [topic] as the title, [area] below it, as the same subpage exists for every area. */
@Composable
internal fun SettingsTopicPage(
    area: SpokenMode,
    topic: SettingsTopic,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    SettingsPage(
        title = stringResource(topic.titleFor(rememberHasMobileData())),
        onBack = onBack,
        modifier = modifier,
        subtitle = stringResource(areaTitle(area)),
        content = content,
    )
}

/** What is set under [topic]: values where one says something on its own, otherwise what the page is about. */
@Composable
private fun topicStatus(area: SpokenMode, topic: SettingsTopic, state: SettingsUiState): String = when (topic) {
    SettingsTopic.SOURCES -> when (area) {
        SpokenMode.MUSIC -> musicSourcesStatus(state)
        SpokenMode.PODCASTS -> podcastSourcesStatus(state)
        SpokenMode.BOOKS -> bookSourcesStatus(state)
    }
    SettingsTopic.PLAYBACK -> when (area) {
        SpokenMode.MUSIC -> joinedStatus(
            stringResource(R.string.settings_status_value, stringResource(R.string.settings_status_replay_gain), stringResource(state.replayGainMode.label)),
            stringResource(R.string.settings_endless_mix).takeIf { state.endlessMix },
            stringResource(R.string.settings_smart_shuffle).takeIf { state.smartShuffle },
        )
        SpokenMode.PODCASTS -> spokenPlaybackStatus(state.podcastEffects, state.podcastSeek, state.autoSleepTimer)
        SpokenMode.BOOKS -> spokenPlaybackStatus(state.bookEffects, state.bookSeek, state.autoSleepTimer)
    }
    SettingsTopic.APPEARANCE -> stringResource(
        when (area) {
            SpokenMode.MUSIC -> R.string.settings_music_appearance_summary
            SpokenMode.PODCASTS -> R.string.settings_podcast_appearance_summary
            SpokenMode.BOOKS -> R.string.settings_book_appearance_summary
        },
    )
    SettingsTopic.DOWNLOADS -> when (area) {
        SpokenMode.MUSIC -> musicDownloadsStatus(state)
        SpokenMode.PODCASTS -> spokenDownloadsStatus(state.podcastEpisodeLimitGb)
        SpokenMode.BOOKS -> spokenDownloadsStatus(state.bookLimitGb)
    }
    SettingsTopic.DATA -> stringResource(R.string.settings_podcast_data_summary)
}

/** "1 server · local music", as far as they are used. */
@Composable
internal fun musicSourcesStatus(state: SettingsUiState): String = joinedStatus(
    serversStatus(state.servers.size),
    stringResource(R.string.settings_status_local_music).takeIf { state.useLocalMedia },
    stringResource(R.string.settings_no_source).takeIf { state.servers.isEmpty() && !state.useLocalMedia },
)

/** Servers, books on the device and ARD Sounds, as far as they are used (review2 Z16). */
@Composable
internal fun bookSourcesStatus(state: SettingsUiState): String = joinedStatus(
    serversStatus(state.audiobookServerCount),
    stringResource(R.string.settings_books_on_device).takeIf { state.useLocalBooks },
    stringResource(R.string.directory_ard_sounds).takeIf { state.ardSoundsBooks },
    stringResource(R.string.settings_no_source)
        .takeIf { state.audiobookServerCount == 0 && !state.useLocalBooks && !state.ardSoundsBooks },
)

/** "2 servers"; nothing without one, "0 servers" would read like a fault. */
@Composable
private fun serversStatus(count: Int): String? =
    if (count > 0) pluralStringResource(R.plurals.settings_server_count, count, count) else null

@Composable
private fun podcastSourcesStatus(state: SettingsUiState): String {
    val refresh = stringResource(R.string.settings_status_value, stringResource(R.string.settings_section_refresh), podcastRefreshLabel(state.podcastRefreshHours))
    val directories = state.podcastDirectories.filter { it in state.enabledPodcastDirectories }.map { stringResource(it.label) }
    return joinedStatus(refresh, *directories.toTypedArray())
}

/** "Speed: 1.25× · −10 s / +30 s · Automatic sleep timer" */
@Composable
private fun spokenPlaybackStatus(effects: SpokenEffects, seek: SeekSteps, sleep: AutoSleepTimer): String = joinedStatus(
    stringResource(R.string.settings_status_value, stringResource(R.string.playback_default_speed), speedLabel(effects.speed)),
    stringResource(R.string.settings_status_seek, resumeSecondsLabel(seek.backSeconds), resumeSecondsLabel(seek.forwardSeconds)),
    stringResource(R.string.settings_auto_sleep).takeIf { sleep.enabled },
)

/** "Favorites · Recently added: 25 albums · At most 10 GB" */
@Composable
private fun musicDownloadsStatus(state: SettingsUiState): String {
    val automatic = listOfNotNull(
        stringResource(UiR.string.server_auto_download).takeIf { state.servers.any { it.autoDownload && it.server.enabled } },
        stringResource(R.string.favorites_title).takeIf { state.autoDownloadFavorites },
        albumsStatus(R.string.home_recently_added, state.autoDownloadNewestAlbums),
        albumsStatus(R.string.home_most_played, state.autoDownloadMostPlayedAlbums),
    ).ifEmpty { listOf(stringResource(R.string.settings_status_no_auto_downloads)) }
    return joinedStatus(*automatic.toTypedArray(), limitStatus(state.musicLimitGb))
}

@Composable
private fun albumsStatus(@StringRes title: Int, count: Int): String? =
    if (count == 0) null else stringResource(R.string.settings_status_value, stringResource(title), "$count")

@Composable
private fun spokenDownloadsStatus(limitGb: Int): String =
    joinedStatus(stringResource(R.string.settings_spoken_downloads_summary), limitStatus(limitGb))

@Composable
private fun limitStatus(gigabytes: Int): String? =
    podcastEpisodeLimitLabel(gigabytes).takeIf { gigabytes != PodcastSettings.NO_EPISODE_LIMIT }

/** The [parts] that apply as one line; a part in the middle is lowercase, alone it starts the line. */
@Composable
private fun joinedStatus(vararg parts: String?): String {
    val joined = stringResource(R.string.summary_joined)
    return parts.filterNotNull().reduce { status, part -> joined.format(status, part) }.replaceFirstChar { it.titlecase() }
}

/** What the subpages open; forms and lists live outside the settings. */
class SettingsTopicActions(
    val onAddMusicServer: () -> Unit,
    val onEditMusicServer: (sourceId: String) -> Unit,
    val onAddBookServer: () -> Unit,
    val onEditBookServer: (serverId: String) -> Unit,
    val onAddWebDav: () -> Unit,
    val onEditWebDav: (serverId: String) -> Unit,
    val onCustomize: (SpokenMode) -> Unit,
    val onOpenSleepTimer: () -> Unit,
    val onAddPodcast: () -> Unit,
    val onOpenArchivedPodcasts: () -> Unit,
)

/** The subpage [topic] of [area]. */
@Composable
fun TopicSettingsScreen(area: SpokenMode, topic: SettingsTopic, onBack: () -> Unit, actions: SettingsTopicActions) {
    val onCustomize = { actions.onCustomize(area) }
    when (area) {
        SpokenMode.MUSIC -> when (topic) {
            SettingsTopic.SOURCES -> MusicSourcesSettings(onBack, actions.onAddMusicServer, actions.onEditMusicServer)
            SettingsTopic.PLAYBACK -> MusicPlaybackSettings(onBack)
            SettingsTopic.APPEARANCE -> MusicAppearanceSettings(onBack, onCustomize)
            SettingsTopic.DOWNLOADS -> MusicDownloadSettings(onBack)
            SettingsTopic.DATA -> Unit
        }
        SpokenMode.PODCASTS -> when (topic) {
            SettingsTopic.SOURCES -> PodcastSourcesSettings(onBack, actions.onAddPodcast, actions.onOpenArchivedPodcasts)
            SettingsTopic.PLAYBACK -> PodcastPlaybackSettings(onBack, actions.onOpenSleepTimer)
            SettingsTopic.APPEARANCE -> PodcastAppearanceSettings(onBack, onCustomize)
            SettingsTopic.DOWNLOADS -> PodcastDownloadSettings(onBack)
            SettingsTopic.DATA -> PodcastDataSettings(onBack)
        }
        SpokenMode.BOOKS -> when (topic) {
            SettingsTopic.SOURCES -> BookSourcesSettings(
                onBack = onBack,
                onAddServer = actions.onAddBookServer,
                onEditServer = actions.onEditBookServer,
                onAddWebDav = actions.onAddWebDav,
                onEditWebDav = actions.onEditWebDav,
            )
            SettingsTopic.PLAYBACK -> BookPlaybackSettings(onBack, actions.onOpenSleepTimer)
            SettingsTopic.APPEARANCE -> BookAppearanceSettings(onBack, onCustomize)
            SettingsTopic.DOWNLOADS -> BookDownloadSettings(onBack)
            SettingsTopic.DATA -> Unit
        }
    }
}
