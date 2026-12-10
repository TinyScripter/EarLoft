package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.notification.AppChannel
import de.kleinabersmart.earloft.notification.ChannelLevel
import de.kleinabersmart.earloft.notification.channelLevel
import de.kleinabersmart.earloft.notification.createAllChannels
import de.kleinabersmart.earloft.notification.shownChannels
import de.kleinabersmart.earloft.wear.WatchTransferWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

/** A channel and how it is set in the Android settings. */
data class NotificationChannelState(val channel: AppChannel, val level: ChannelLevel)

data class NotificationSettingsUiState(
    /** `false`: the app may show no notifications at all (permission refused or switched off in the Android settings). */
    val appEnabled: Boolean = true,
    /** `null` while loading. */
    val channels: List<NotificationChannelState>? = null,
)

/**
 * Settings → General → Notifications: which notifications there are and how each is set. The app doesn't store anything of its
 * own; Android keeps the setting of every channel, and the page links there (decision of the user, 2026-12-10). Read again
 * whenever the page comes back ([refresh]), since the user changes the channels outside the app.
 */
@HiltViewModel
class NotificationSettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    spokenSettings: SpokenSettings,
) : ViewModel() {

    private val reads = MutableStateFlow(0)

    val state: StateFlow<NotificationSettingsUiState> = combine(spokenSettings.areas, reads) { areas, _ ->
        readChannels(context, shownChannels(areas, WatchTransferWorker.isUsed))
    }
        // A channel that doesn't exist yet (no notification of its kind so far) can't be opened in the Android settings.
        .onStart { createAllChannels(context) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationSettingsUiState())

    fun refresh() = reads.update { it + 1 }
}

/** The current setting of [channels]; one that is missing (deleted by someone else) is left out. */
internal fun readChannels(context: Context, channels: List<AppChannel>): NotificationSettingsUiState {
    val manager = NotificationManagerCompat.from(context)
    return NotificationSettingsUiState(
        appEnabled = manager.areNotificationsEnabled(),
        channels = channels.mapNotNull { channel ->
            manager.getNotificationChannelCompat(channel.id)?.let { NotificationChannelState(channel, channelLevel(it.importance)) }
        },
    )
}
