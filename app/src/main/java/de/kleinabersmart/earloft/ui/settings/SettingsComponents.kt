package de.kleinabersmart.earloft.ui.settings

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Checkbox
import de.kleinabersmart.earloft.core.model.SpokenServer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import de.kleinabersmart.earloft.ui.components.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.SpokenEffects
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.spoken.volumeBoostLabel
import de.kleinabersmart.earloft.core.data.spoken.ResumeRule
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.LibraryScanWorker
import de.kleinabersmart.earloft.core.data.sync.LongScanState
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.model.MobileStreamQuality
import de.kleinabersmart.earloft.core.model.ReplayGainMode
import de.kleinabersmart.earloft.core.playback.ReplayGainSettings
import de.kleinabersmart.earloft.ui.theme.ThemeMode
import de.kleinabersmart.earloft.core.data.R as DataR
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkSettingsButton
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.permission.blockedByHomeNetwork
import de.kleinabersmart.earloft.core.ui.settings.notServerText
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.permission.rememberLocalNetworkGranted
import de.kleinabersmart.earloft.core.ui.settings.unreachableText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookItem
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow

/** Row that opens a selection dialog or similar; [value] is the current value. */
@Composable
internal fun ClickRow(title: String, value: String, icon: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(value) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * Selection of a value with radio rows; a tap selects and closes. [description] appears once above the rows, [footer]
 * below them (e.g. a slider for a custom value).
 */
@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    summary: @Composable (T) -> String? = { null },
    description: String? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                description?.let { Text(it, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium) }
                options.forEach { option ->
                    val optionSummary = summary(option)
                    ListItem(
                        headlineContent = { Text(label(option)) },
                        supportingContent = optionSummary?.let { { Text(it) } },
                        leadingContent = { RadioButton(selected = option == selected, onClick = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.selectable(selected = option == selected, role = Role.RadioButton) { onSelect(option) },
                    )
                }
                footer?.invoke()
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) }
        },
    )
}

/** The value is only saved on release. */
@Composable
internal fun PreAmpRow(preAmpDb: Float, enabled: Boolean, onPreAmpChange: (Float) -> Unit) {
    var value by remember(preAmpDb) { mutableFloatStateOf(preAmpDb) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.settings_pre_amp)) },
        supportingContent = {
            Column {
                Text(stringResource(R.string.settings_pre_amp_summary))
                val shown = stringResource(R.string.settings_pre_amp_value, value)
                Slider(
                    value = value,
                    onValueChange = { value = it },
                    onValueChangeFinished = { onPreAmpChange(value) },
                    // TalkBack reads the decibels, not a percentage of the range (review2 J97).
                    modifier = Modifier.semantics { stateDescription = shown },
                    valueRange = ReplayGainSettings.MIN_PRE_AMP_DB..ReplayGainSettings.MAX_PRE_AMP_DB,
                    steps = (ReplayGainSettings.MAX_PRE_AMP_DB - ReplayGainSettings.MIN_PRE_AMP_DB).toInt() - 1,
                    enabled = enabled,
                )
            }
        },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_volume_up), contentDescription = null) },
        trailingContent = { Text(stringResource(R.string.settings_pre_amp_value, value)) },
    )
}

@Composable
internal fun podcastRefreshLabel(hours: Int): String =
    if (hours == 0) {
        stringResource(R.string.settings_podcast_refresh_off)
    } else {
        pluralStringResource(R.plurals.settings_podcast_refresh_every, hours, hours)
    }

@Composable
internal fun podcastDeleteHeardLabel(days: Int): String = when (days) {
    PodcastSettings.DELETE_HEARD_NEVER -> stringResource(R.string.settings_podcast_delete_heard_never)
    PodcastSettings.DELETE_HEARD_IMMEDIATELY -> stringResource(R.string.settings_podcast_delete_heard_now)
    else -> pluralStringResource(R.plurals.settings_podcast_delete_heard_after, days, days)
}

@Composable
internal fun podcastEpisodeLimitLabel(gigabytes: Int): String =
    if (gigabytes == PodcastSettings.NO_EPISODE_LIMIT) {
        stringResource(R.string.settings_podcast_episode_limit_none)
    } else {
        stringResource(R.string.settings_podcast_episode_limit_gb, gigabytes)
    }

@Composable
internal fun syncIntervalLabel(days: Int): String = stringResource(
    when (days) {
        LibrarySettings.SYNC_NEVER -> R.string.settings_sync_never
        1 -> R.string.settings_sync_daily
        7 -> R.string.settings_sync_weekly
        else -> R.string.settings_sync_monthly
    },
)

internal val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }

internal val MobileStreamQuality.label: Int
    get() = when (this) {
        MobileStreamQuality.ORIGINAL -> R.string.stream_quality_original
        MobileStreamQuality.OPUS_192 -> R.string.stream_quality_opus_192
        MobileStreamQuality.OPUS_128 -> R.string.stream_quality_opus_128
    }

internal val ReplayGainMode.label: Int
    get() = when (this) {
        ReplayGainMode.OFF -> R.string.replay_gain_off
        ReplayGainMode.TRACK -> R.string.replay_gain_track
        ReplayGainMode.ALBUM -> R.string.replay_gain_album
        ReplayGainMode.AUTO -> R.string.replay_gain_auto
    }

/** "30 s", "5 min", "1 h" – for pause and rewind durations. */
@Composable
internal fun resumeSecondsLabel(seconds: Int): String = when {
    seconds == 0 -> stringResource(R.string.settings_resume_rewind_off)
    seconds % 3600 == 0 -> stringResource(R.string.settings_resume_hours, seconds / 3600)
    seconds % 60 == 0 -> stringResource(R.string.settings_resume_minutes, seconds / 60)
    else -> stringResource(R.string.settings_resume_seconds, seconds)
}

/** The two rows "Rewind after pausing for …" and "Rewind by …" including their selection dialogs. */
@Composable
internal fun ResumeRows(rule: ResumeRule, icon: Int, keyPrefix: String, onChange: (ResumeRule) -> Unit) {
    var choosingAfter by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    var choosingRewind by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    ClickRow(
        title = stringResource(R.string.settings_resume_after),
        value = resumeSecondsLabel(rule.afterSeconds),
        icon = icon,
        onClick = { choosingAfter = true },
    )
    ClickRow(
        title = stringResource(R.string.settings_resume_rewind),
        value = resumeSecondsLabel(rule.rewindSeconds),
        icon = icon,
        onClick = { choosingRewind = true },
    )
    if (choosingAfter) {
        ChoiceDialog(
            title = stringResource(R.string.settings_resume_after),
            options = (ResumeRule.AFTER_CHOICES + rule.afterSeconds).distinct().sorted(),
            selected = rule.afterSeconds,
            label = { resumeSecondsLabel(it) },
            onSelect = {
                onChange(rule.copy(afterSeconds = it))
                choosingAfter = false
            },
            onDismiss = { choosingAfter = false },
        )
    }
    if (choosingRewind) {
        ChoiceDialog(
            title = stringResource(R.string.settings_resume_rewind),
            options = (ResumeRule.REWIND_CHOICES + rule.rewindSeconds).distinct().sorted(),
            selected = rule.rewindSeconds,
            label = { resumeSecondsLabel(it) },
            onSelect = {
                onChange(rule.copy(rewindSeconds = it))
                choosingRewind = false
            },
            onDismiss = { choosingRewind = false },
        )
    }
}

/** The two rows "Rewind via button" and "Fast forward via button" including their selection dialogs. */
@Composable
internal fun SeekRows(steps: SeekSteps, keyPrefix: String, onChange: (SeekSteps) -> Unit) {
    var choosingBack by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    var choosingForward by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    ClickRow(
        title = stringResource(R.string.settings_seek_back),
        value = resumeSecondsLabel(steps.backSeconds),
        icon = DesignR.drawable.ic_replay,
        onClick = { choosingBack = true },
    )
    ClickRow(
        title = stringResource(R.string.settings_seek_forward),
        value = resumeSecondsLabel(steps.forwardSeconds),
        icon = DesignR.drawable.ic_forward,
        onClick = { choosingForward = true },
    )
    if (choosingBack) {
        ChoiceDialog(
            title = stringResource(R.string.settings_seek_back),
            options = (SeekSteps.CHOICES + steps.backSeconds).distinct().sorted(),
            selected = steps.backSeconds,
            label = { resumeSecondsLabel(it) },
            onSelect = {
                onChange(steps.copy(backSeconds = it))
                choosingBack = false
            },
            onDismiss = { choosingBack = false },
        )
    }
    if (choosingForward) {
        ChoiceDialog(
            title = stringResource(R.string.settings_seek_forward),
            options = (SeekSteps.CHOICES + steps.forwardSeconds).distinct().sorted(),
            selected = steps.forwardSeconds,
            label = { resumeSecondsLabel(it) },
            onSelect = {
                onChange(steps.copy(forwardSeconds = it))
                choosingForward = false
            },
            onDismiss = { choosingForward = false },
        )
    }
}

/** "1.25×" – as in the player, without superfluous zeros. */
@Composable
internal fun speedLabel(speed: Float): String =
    stringResource(R.string.spoken_speed_value, "%.2f".format(speed).trimEnd('0').trimEnd(',', '.'))

/** An area's defaults for speed, trim silence and volume boost (concept 12.4). */
@Composable
internal fun EffectRows(effects: SpokenEffects, keyPrefix: String, onChange: (SpokenEffects) -> Unit) {
    var choosingSpeed by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    var choosingBoost by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    ClickRow(
        title = stringResource(R.string.playback_default_speed),
        value = speedLabel(effects.speed),
        icon = DesignR.drawable.ic_speed,
        onClick = { choosingSpeed = true },
    )
    SwitchRow(
        title = stringResource(R.string.playback_skip_silence),
        summary = stringResource(R.string.playback_skip_silence_summary),
        icon = DesignR.drawable.ic_content_cut,
        checked = effects.skipSilence,
        onCheckedChange = { onChange(effects.copy(skipSilence = it)) },
    )
    ClickRow(
        title = stringResource(R.string.playback_volume_boost),
        value = volumeBoostLabel(effects.volumeBoostDb),
        icon = DesignR.drawable.ic_volume_up,
        onClick = { choosingBoost = true },
    )
    if (choosingSpeed) {
        ChoiceDialog(
            title = stringResource(R.string.playback_default_speed),
            options = (SpokenEffects.SPEED_CHOICES + effects.speed).distinct().sorted(),
            selected = effects.speed,
            label = { speedLabel(it) },
            onSelect = {
                onChange(effects.copy(speed = it))
                choosingSpeed = false
            },
            onDismiss = { choosingSpeed = false },
        )
    }
    if (choosingBoost) {
        ChoiceDialog(
            title = stringResource(R.string.playback_volume_boost),
            options = SpokenEffects.VOLUME_BOOST_CHOICES,
            selected = effects.volumeBoostDb,
            label = { volumeBoostLabel(it) },
            onSelect = {
                onChange(effects.copy(volumeBoostDb = it))
                choosingBoost = false
            },
            onDismiss = { choosingBoost = false },
        )
    }
}

