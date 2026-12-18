package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.notification.AppChannel
import de.kleinabersmart.earloft.notification.ChannelGroup
import de.kleinabersmart.earloft.notification.ChannelLevel
import de.kleinabersmart.earloft.ui.permission.NotificationPermission
import de.kleinabersmart.earloft.ui.permission.rememberNotificationPermissionRequester
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.startOrHint
import androidx.compose.runtime.getValue
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage

/**
 * Settings → General → Notifications: one row per notification channel with its current setting; a tap opens the channel in
 * the Android settings, where the user turns it off or chooses silent, with sound or pop-up.
 */
@Composable
fun NotificationSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NotificationSettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Back from the Android settings.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val requestPermission = rememberNotificationPermissionRequester { viewModel.refresh() }
    // Without the permission the channel pages can't switch anything on; Android 13+ asks, below that the app's page opens.
    val allow = {
        if (!NotificationPermission.isGranted(context)) requestPermission() else context.openAppNotificationSettings()
    }
    val channels = state.channels.orEmpty()

    SettingsPage(stringResource(R.string.settings_notifications), onBack, modifier) {
        if (!state.appEnabled) {
            group("disabled") {
                row("disabled-hint") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_notifications_disabled)) },
                        supportingContent = { Text(stringResource(R.string.settings_notifications_disabled_summary)) },
                        leadingContent = {
                            Icon(painterResource(DesignR.drawable.ic_error), contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        modifier = Modifier.clickable(onClick = allow),
                    )
                }
            }
        }
        ChannelGroup.entries.forEach { section ->
            group(section.name, section.title) {
                channels.filter { it.channel.group == section }.forEach { channelState ->
                    row(channelState.channel.id) {
                        ChannelRow(
                            channel = channelState.channel,
                            // Everything is off while the app may show nothing, whatever the channel says.
                            level = if (state.appEnabled) channelState.level else ChannelLevel.OFF,
                            onClick = { if (state.appEnabled) context.openChannelSettings(channelState.channel.id) else allow() },
                        )
                    }
                }
            }
            if (section == ChannelGroup.NEW_CONTENT && channels.any { it.channel == AppChannel.NEW_EPISODES }) {
                item(key = "new-episodes-hint") { Hint(R.string.settings_notifications_podcast_hint) }
            }
        }
        if (state.channels != null) item(key = "hint") { Hint(R.string.settings_notifications_hint) }
    }
}

@Composable
private fun ChannelRow(channel: AppChannel, level: ChannelLevel, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(channel.title)) },
        supportingContent = {
            Column {
                Text(
                    stringResource(level.label),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (level == ChannelLevel.OFF) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
                Text(stringResource(channel.summary))
            }
        },
        leadingContent = { Icon(painterResource(channel.icon), contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun Hint(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
}

private val ChannelGroup.title: Int
    get() = when (this) {
        ChannelGroup.NEW_CONTENT -> R.string.settings_notifications_section_new
        ChannelGroup.PROBLEMS -> R.string.settings_notifications_section_problems
        ChannelGroup.PROGRESS -> R.string.settings_notifications_section_progress
    }

private val ChannelLevel.label: Int
    get() = when (this) {
        ChannelLevel.OFF -> R.string.notification_level_off
        ChannelLevel.MINIMIZED -> R.string.notification_level_minimized
        ChannelLevel.SILENT -> R.string.notification_level_silent
        ChannelLevel.SOUND -> R.string.notification_level_sound
        ChannelLevel.POP_UP -> R.string.notification_level_pop_up
    }

private fun Context.openChannelSettings(channelId: String) = startOrHint(this) {
    startActivity(
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
    )
}

private fun Context.openAppNotificationSettings() = startOrHint(this) {
    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
}
