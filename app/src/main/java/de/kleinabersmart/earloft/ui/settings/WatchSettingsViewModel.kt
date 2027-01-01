package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.wear.WatchSpoken
import de.kleinabersmart.earloft.core.data.wear.WearSelectionRepository
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarMessage
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import de.kleinabersmart.earloft.core.wearsync.WearQuality
import de.kleinabersmart.earloft.core.wearsync.WearStatusDto
import de.kleinabersmart.earloft.wear.WatchSettings
import de.kleinabersmart.earloft.wear.WatchSettingsRepository
import de.kleinabersmart.earloft.wear.WatchStatusRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WatchSelectionItem(
    val kind: WearSelectionKind,
    val refId: Long?,
    val title: String,
    val songCount: Int,
)

/** A single selected episode or book (Wear concept 16.1/16.2); [subtitle] is the podcast or the author. */
data class WatchEpisodeItem(
    val bookId: Long,
    val title: String,
    val subtitle: String,
    val isBook: Boolean = false,
)

data class WatchSettingsUiState(
    val settings: WatchSettings = WatchSettings(),
    /** `null` = loading. */
    val selections: List<WatchSelectionItem>? = null,
    val episodes: List<WatchEpisodeItem> = emptyList(),
    /** The watch's last report; `null` as long as it hasn't reported anything. */
    val status: WearStatusDto? = null,
    /** A music source that can't transcode (WebDAV share): the watch always gets its originals, whatever the quality. */
    val hasOriginalOnlySource: Boolean = false,
)

@HiltViewModel
class WatchSettingsViewModel @Inject constructor(
    private val watchSettings: WatchSettingsRepository,
    private val selections: WearSelectionRepository,
    private val episodes: WatchSpoken,
    private val userDataBackup: UserDataBackup,
    private val watchStatus: WatchStatusRepository,
    private val snackbars: Snackbars,
    @param:ApplicationContext private val context: Context,
    servers: ServerRepository,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : ViewModel() {

    val state: StateFlow<WatchSettingsUiState> = combine(
        watchSettings.settings,
        selections.content(),
        episodes.content(),
        watchStatus.status,
        servers.servers().map { list -> list.any { it.enabled && it.type == SourceType.WEBDAV } }.distinctUntilChanged(),
    ) { settings, content, podcasts, status, originalOnly ->
        val feedTitles = podcasts.feeds.associate { it.feedId to it.title }
        WatchSettingsUiState(
            settings = settings,
            selections = content.selections.map { WatchSelectionItem(it.kind, it.refId, it.title, it.songIds.size) },
            episodes = podcasts.episodes.map { WatchEpisodeItem(it.bookId, it.title, feedTitles[it.feedId].orEmpty()) } +
                podcasts.books.map { WatchEpisodeItem(it.bookId, it.title, it.author, isBook = true) },
            status = status,
            hasOriginalOnlySource = originalOnly,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WatchSettingsUiState())

    fun setQuality(quality: WearQuality) = launch { watchSettings.setQuality(quality) }

    fun setStorageLimitGb(gigabytes: Int?) = launch { watchSettings.setStorageLimitGb(gigabytes) }

    fun setRequireCharging(requireCharging: Boolean) = launch { watchSettings.setRequireCharging(requireCharging) }

    fun remove(item: WatchSelectionItem) = launch { selections.setSelected(item.kind, item.refId, selected = false) }

    /** "Undo" after [remove]: selected again (the watch loads it again if it already deleted it). */
    fun restore(item: WatchSelectionItem) = launch { selections.setSelected(item.kind, item.refId, selected = true) }

    fun removeEpisode(item: WatchEpisodeItem) = launch { episodes.setSelected(item.bookId, selected = false) }

    /** "Undo" after [removeEpisode]. */
    fun restoreEpisode(item: WatchEpisodeItem) = launch { episodes.setSelected(item.bookId, selected = true) }

    /** "Try again" below the last error (E15); the next report of the watch shows whether it helped. */
    fun retryDownloads() = launch {
        val reached = watchStatus.retryDownloads()
        snackbars.show(SnackbarMessage(context.getString(if (reached) R.string.watch_retry_sent else R.string.watch_retry_failed)))
    }

    fun clear() = launch {
        selections.clear()
        episodes.clear()
        // What a restore still keeps waiting must not come back later (review6 X43).
        userDataBackup.forgetWaitingWatchSelections(selections = true, episodes = true, books = true)
    }

    /** Changes finish in the app scope: "Undo" in the snackbar still works after leaving the page (review D13, H12). */
    private fun launch(block: suspend () -> Unit) {
        applicationScope.launch(Dispatchers.Main.immediate) { block() }
    }
}
