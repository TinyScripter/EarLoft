package de.kleinabersmart.earloft.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySyncer
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.ui.permission.audioProblem
import de.kleinabersmart.earloft.ui.permission.rememberAudioPermissionRequester
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Whether the files on this device are a source, for the hints of empty areas; `null` until read. */
@HiltViewModel
class EmptyAreaViewModel @Inject constructor(
    private val librarySettings: LibrarySettings,
    private val spokenSettings: SpokenSettings,
    librarySyncer: LibrarySyncer,
    libraryRefresher: LibraryRefresher,
) : ViewModel() {
    val localMusic: StateFlow<Boolean?> = librarySettings.useLocalMedia.orUnread()
    val localBooks: StateFlow<Boolean?> = spokenSettings.useLocalBooks.orUnread()
    val musicSyncing: StateFlow<Boolean?> =
        combine(librarySyncer.activeSyncs, libraryRefresher.firstLocalScan) { active, firstScan -> active > 0 || firstScan }.orUnread()

    fun useLocalMusic() {
        viewModelScope.launch { librarySettings.setUseLocalMedia(true) }
    }

    fun useLocalBooks() {
        viewModelScope.launch { spokenSettings.setUseLocalBooks(true) }
    }

    private fun Flow<Boolean>.orUnread(): StateFlow<Boolean?> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** No music: the music on this device and a server as equal ways; once the device is a source, that nothing was found there. */
@Composable
fun EmptyMusicHint(onAddServer: () -> Unit, viewModel: EmptyAreaViewModel = hiltViewModel()) {
    val local by viewModel.localMusic.collectAsStateWithLifecycle()
    val syncing by viewModel.musicSyncing.collectAsStateWithLifecycle()
    val request = rememberAudioPermissionRequester { if (it) viewModel.useLocalMusic() }
    val server = EmptyAreaAction(stringResource(R.string.home_setup_server), onClick = onAddServer)
    when {
        local == null || syncing == null -> Unit
        syncing == true -> EmptyHint(stringResource(R.string.library_syncing))
        local == true -> EmptyAreaHint(SpokenMode.MUSIC, stringResource(R.string.library_empty_on_device), listOf(server))
        else -> EmptyAreaHint(
            SpokenMode.MUSIC,
            stringResource(R.string.library_empty),
            listOf(EmptyAreaAction(stringResource(R.string.settings_local_media), request.audioProblem(), request), server),
        )
    }
}

/** No source for books: those on this device, or one of the others on the page with all of them ([onOtherSource]). */
@Composable
fun EmptyBooksHint(onOtherSource: () -> Unit, viewModel: EmptyAreaViewModel = hiltViewModel()) {
    val request = rememberAudioPermissionRequester { if (it) viewModel.useLocalBooks() }
    EmptyAreaHint(
        SpokenMode.BOOKS,
        stringResource(R.string.spoken_no_server),
        listOf(
            EmptyAreaAction(stringResource(R.string.settings_local_books), request.audioProblem(), request),
            EmptyAreaAction(stringResource(R.string.spoken_other_source), onClick = onOtherSource),
        ),
    )
}

/** The books on this device are a source; `null` until read. */
@Composable
fun localBooksOn(viewModel: EmptyAreaViewModel = hiltViewModel()): Boolean? {
    val on by viewModel.localBooks.collectAsStateWithLifecycle()
    return on
}
