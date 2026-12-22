package de.kleinabersmart.earloft.automotive.settings

import android.content.Context
import android.os.UserManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySyncer
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.download.DownloadSettings
import de.kleinabersmart.earloft.core.model.MobileStreamQuality
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.orOnError
import de.kleinabersmart.earloft.core.ui.settings.ServerItem
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The car's settings page (concept 18.4): the music servers with their state, the quality of streams over the car's mobile data
 * (concept 18.8), the areas, and whether this profile may set anything up.
 * Audiobookshelf servers and book shares come from the shared view models of their forms, as on the phone.
 */
@HiltViewModel
class CarSettingsViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val serverRepository: ServerRepository,
    private val spokenSettings: SpokenSettings,
    private val librarySettings: LibrarySettings,
    registry: DataSourceRegistry,
    syncer: LibrarySyncer,
    downloadSettings: DownloadSettings,
    longScans: LongScans,
) : ViewModel() {

    /**
     * A guest profile or a fleet car forbids adding accounts (`DISALLOW_MODIFY_ACCOUNTS`): no servers are set up or removed there
     * and no form opens, a hint says so (decision A4, instead of a system account). Switching a server that is there on or off,
     * syncing it and the device sync page stay (decided 2026-12-22, review 10 A4).
     */
    val setupBlocked: Boolean =
        context.getSystemService(UserManager::class.java)?.hasUserRestriction(UserManager.DISALLOW_MODIFY_ACCOUNTS) == true

    init {
        // Loads the sources, so a password that can't be read anymore shows in its row right away (as in the phone's settings).
        viewModelScope.launch { registry.servers() }
    }

    /** `null` until the database has answered, so "No server" doesn't flash up. Plex's tag hint needs a request and stays off here. */
    val servers: StateFlow<List<ServerItem>?> = combine(
        serverRepository.servers(),
        syncer.failures,
        registry.unusableServers,
        downloadSettings.autoDownloadServers,
        longScans.states,
    ) { servers, failures, unusable, autoServers, scans ->
        servers.map {
            ServerItem(
                server = it,
                error = failures[it.sourceId],
                passwordLost = it.sourceId in unusable,
                autoDownload = it.sourceId in autoServers,
                longScan = scans[it.sourceId],
            )
        }
    }.orOnError(emptyList()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val areas: StateFlow<List<SpokenMode>> =
        spokenSettings.areas.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpokenMode.entries)

    /** `null` until read, so no option flashes up as selected. */
    val streamQuality: StateFlow<MobileStreamQuality?> =
        librarySettings.mobileStreamQuality.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun syncNow(sourceId: String) = serverRepository.syncNow(sourceId)

    fun setStreamQuality(quality: MobileStreamQuality) {
        viewModelScope.launch { librarySettings.setMobileStreamQuality(quality) }
    }

    fun setServerEnabled(sourceId: String, enabled: Boolean) {
        viewModelScope.launch { serverRepository.setEnabled(sourceId, enabled) }
    }

    fun setAreaEnabled(area: SpokenMode, enabled: Boolean) {
        viewModelScope.launch { spokenSettings.setAreaEnabled(area, enabled) }
    }
}
