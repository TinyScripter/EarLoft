package de.kleinabersmart.earloft.automotive.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.core.download.SharedDownloadLimit
import de.kleinabersmart.earloft.core.download.SharedLimitChoice
import de.kleinabersmart.earloft.core.download.SharedLimitDownloads
import de.kleinabersmart.earloft.core.download.SharedLimitSettings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Car → Settings → Downloads (concept 18.8): the areas, the limit, what is taken and "Delete all". */
@HiltViewModel
class CarDownloadsViewModel @Inject constructor(
    private val settings: SharedLimitSettings,
    private val downloads: SharedLimitDownloads,
    limit: SharedDownloadLimit,
) : ViewModel() {

    val rules: SharedDownloadLimit = limit

    /** `null` until the settings are read, so the switches don't flip over. */
    val choice: StateFlow<SharedLimitChoice?> = settings.choice.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val usedBytes: StateFlow<Long?> = downloads.usedBytes.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setEpisodes(enabled: Boolean) = launch { settings.setEpisodes(enabled) }

    fun setBooks(enabled: Boolean) = launch { settings.setBooks(enabled) }

    fun setMusic(enabled: Boolean) = launch { settings.setMusic(enabled) }

    fun setLimitGb(gb: Int) = launch { settings.setLimitGb(gb) }

    fun deleteAll() = launch { downloads.deleteAll() }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
