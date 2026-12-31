package de.kleinabersmart.earloft.ui.settings

import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Checkbox
import de.kleinabersmart.earloft.core.model.SpokenServer
import androidx.compose.foundation.clickable
import de.kleinabersmart.earloft.core.data.repository.hasMobileData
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
import de.kleinabersmart.earloft.core.model.AutoSleepTimer
import de.kleinabersmart.earloft.core.model.SourceType
import android.text.format.DateFormat
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import java.util.Calendar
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
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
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
import de.kleinabersmart.earloft.core.ui.settings.streamQualityLabel
import de.kleinabersmart.earloft.core.ui.settings.unreachableText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookItem
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow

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
    get() = streamQualityLabel(this)

internal val ReplayGainMode.label: Int
    get() = when (this) {
        ReplayGainMode.OFF -> R.string.replay_gain_off
        ReplayGainMode.TRACK -> R.string.replay_gain_track
        ReplayGainMode.ALBUM -> R.string.replay_gain_album
        ReplayGainMode.AUTO -> R.string.replay_gain_auto
    }

internal val SeekBarStyle.label: Int
    get() = when (this) {
        SeekBarStyle.BARS -> R.string.seek_bar_bars
        SeekBarStyle.WAVEFORM -> R.string.seek_bar_waveform
        SeekBarStyle.PLAIN -> R.string.seek_bar_plain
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


/**
 * The automatic sleep timer for books and episodes ([AutoSleepTimer]): a switch, and while it is on the window (from, until) and the
 * duration. One setting for both sections, on the shared page of the sleep timer.
 */
@Composable
internal fun AutoSleepRows(timer: AutoSleepTimer, keyPrefix: String, onChange: (AutoSleepTimer) -> Unit) {
    var choosingFrom by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    var choosingUntil by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    var choosingMinutes by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    SwitchRow(
        title = stringResource(R.string.settings_auto_sleep),
        summary = stringResource(R.string.settings_auto_sleep_summary),
        icon = DesignR.drawable.ic_bedtime,
        checked = timer.enabled,
        onCheckedChange = { onChange(timer.copy(enabled = it)) },
    )
    if (!timer.enabled) return
    ClickRow(
        title = stringResource(R.string.settings_auto_sleep_from),
        value = timeOfDayLabel(timer.fromMinute),
        icon = DesignR.drawable.ic_schedule,
        onClick = { choosingFrom = true },
    )
    ClickRow(
        title = stringResource(R.string.settings_auto_sleep_until),
        value = timeOfDayLabel(timer.untilMinute),
        icon = DesignR.drawable.ic_schedule,
        onClick = { choosingUntil = true },
    )
    ClickRow(
        title = stringResource(R.string.settings_auto_sleep_duration),
        value = pluralStringResource(R.plurals.sleep_timer_minutes, timer.minutes, timer.minutes),
        icon = DesignR.drawable.ic_bedtime,
        onClick = { choosingMinutes = true },
    )
    if (choosingFrom) {
        TimeOfDayDialog(
            title = stringResource(R.string.settings_auto_sleep_from),
            minuteOfDay = timer.fromMinute,
            onConfirm = {
                onChange(timer.copy(fromMinute = it))
                choosingFrom = false
            },
            onDismiss = { choosingFrom = false },
        )
    }
    if (choosingUntil) {
        TimeOfDayDialog(
            title = stringResource(R.string.settings_auto_sleep_until),
            minuteOfDay = timer.untilMinute,
            onConfirm = {
                onChange(timer.copy(untilMinute = it))
                choosingUntil = false
            },
            onDismiss = { choosingUntil = false },
        )
    }
    if (choosingMinutes) {
        ChoiceDialog(
            title = stringResource(R.string.settings_auto_sleep_duration),
            options = (AutoSleepTimer.MINUTE_CHOICES + timer.minutes).distinct().sorted(),
            selected = timer.minutes,
            label = { pluralStringResource(R.plurals.sleep_timer_minutes, it, it) },
            onSelect = {
                onChange(timer.copy(minutes = it))
                choosingMinutes = false
            },
            onDismiss = { choosingMinutes = false },
        )
    }
}

/** A time of day ([minuteOfDay]) as the system shows it (12 or 24 hours). */
@Composable
private fun timeOfDayLabel(minuteOfDay: Int): String {
    val context = LocalContext.current
    return remember(minuteOfDay, context) {
        val time = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minuteOfDay / MINUTES_PER_HOUR)
            set(Calendar.MINUTE, minuteOfDay % MINUTES_PER_HOUR)
        }
        DateFormat.getTimeFormat(context).format(time.time)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeOfDayDialog(title: String, minuteOfDay: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state = rememberTimePickerState(
        initialHour = minuteOfDay / MINUTES_PER_HOUR,
        initialMinute = minuteOfDay % MINUTES_PER_HOUR,
        is24Hour = DateFormat.is24HourFormat(context),
    )
    // The dial does not fit into a low window (phone in landscape): it would cover its own minute field.
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { if (windowHeight < TIME_DIAL_MIN_WINDOW_HEIGHT) TimeInput(state) else TimePicker(state) },
        confirmButton = {
            TextButton(onClick = { onConfirm(state.hour * MINUTES_PER_HOUR + state.minute) }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

private const val MINUTES_PER_HOUR = 60

/** Below this window height the time dialog shows input fields instead of the dial. */
private val TIME_DIAL_MIN_WINDOW_HEIGHT = 600.dp

/**
 * Whether the device has mobile data. Without (most tablets) the settings for it are hidden: metered networks count as Wi-Fi
 * there ([hasMobileData]).
 */
@Composable
internal fun rememberHasMobileData(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.hasMobileData() }
}

/** Way to the order and visibility of the shelves on Home and the tabs of the library. */
@Composable
internal fun CustomizeRow(onClick: () -> Unit) {
    ClickRow(
        title = stringResource(R.string.customize_title),
        value = stringResource(R.string.customize_summary),
        icon = DesignR.drawable.ic_view_agenda,
        onClick = onClick,
    )
}

@Composable
internal fun RefreshRow(title: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_sync), contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Asking before streaming concerns podcasts and audiobooks alike, so the switch is on the download page of both. */
@Composable
internal fun AskMobileStreamRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SwitchRow(
        title = stringResource(R.string.settings_ask_mobile_stream),
        summary = stringResource(R.string.settings_ask_mobile_stream_summary),
        icon = DesignR.drawable.ic_signal_cellular,
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

/** Way to the sleep timer's settings, which podcasts and audiobooks share. */
@Composable
internal fun SleepTimerRow(timer: AutoSleepTimer, onClick: () -> Unit) {
    ClickRow(
        title = stringResource(R.string.sleep_timer_title),
        value = if (timer.enabled) {
            stringResource(R.string.settings_sleep_timer_automatic, timeOfDayLabel(timer.fromMinute), timeOfDayLabel(timer.untilMinute))
        } else {
            stringResource(R.string.settings_sleep_timer_summary)
        },
        icon = DesignR.drawable.ic_bedtime,
        onClick = onClick,
    )
}
