package de.kleinabersmart.earloft.core.download

import android.util.Log
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.sync.LibraryChangeListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the automatic downloads up to date:
 * - **Favorites** (songs, albums, optionally artists): at startup and on every change of the favorites or the settings.
 * - **Whole servers:** at startup, when the setting changes and after every sync (new songs).
 * - **Newest and most played albums:** at startup, when the settings change, after every sync (including the songs of a
 *   new album that only arrived after it first appeared) and as soon as the selection of albums changes.
 * - **Smart playlists** switched to be kept up to date: at startup, after every sync and when the switch or their rules change. Their
 *   songs are only chosen anew about once a day ([DownloadRepository.reconcileSmartPlaylists]).
 *
 * Before each reconcile what the backup knows applies ([UserDataBackup.applyWaiting]): after a device change the songs whose
 * download the user removed come back with the sync, and would be downloaded before their exclusion is restored otherwise.
 *
 * With a music limit ([DownloadSettings.musicLimitGb]) each reconcile plans all automations together ([DownloadRepository.applyMusicLimit]),
 * and so does every change of the limit and of the downloads (the user's own take room, a removed one makes room). Every
 * reconcile also runs again when the limit changes: without one they download everything again.
 *
 * None of them runs under a [SharedDownloadLimit] (car): there [SharedLimitDownloads] picks the favorites within the limit.
 */
@Singleton
class AutoDownloads @Inject constructor(
    private val settings: DownloadSettings,
    private val repository: DownloadRepository,
    private val userData: UserDataBackup,
    private val sharedLimit: Optional<SharedDownloadLimit>,
) : LibraryChangeListener {
    private val started = AtomicBoolean(false)
    private val syncsFinished = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start(scope: CoroutineScope) {
        if (sharedLimit.isPresent || !started.compareAndSet(false, true)) return
        scope.launch {
            // Room reports every change to `songs` (every sync step); only reconcile when the wanted songs change.
            combine(settings.autoDownloadFavorites, settings.autoDownloadFavoriteArtists, settings.musicLimitGb) { enabled, artists, _ ->
                enabled to artists
            }
                .flatMapLatest { (enabled, artists) ->
                    repository.favoriteSongIds(artists).distinctUntilChanged().map { enabled to artists }
                }
                .collectLatest { (enabled, artists) ->
                    applyBackup()
                    repository.reconcileFavoriteDownloads(enabled, artists)
                }
        }
        scope.launch {
            combine(settings.autoDownloadServers, settings.musicLimitGb, syncsFinished.onStart { emit(Unit) }) { sourceIds, _, _ -> sourceIds }
                .collectLatest {
                    applyBackup()
                    repository.reconcileServerDownloads(it)
                }
        }
        scope.launch {
            combine(
                settings.autoDownloadNewestAlbums,
                settings.autoDownloadMostPlayedAlbums,
                combine(settings.autoDownloadFavorites, settings.autoDownloadFavoriteArtists, ::Pair),
                settings.musicLimitGb,
                syncsFinished.onStart { emit(Unit) },
            ) { newest, mostPlayed, (keepFavorites, favoriteArtists), _, _ -> AlbumRule(newest, mostPlayed, keepFavorites, favoriteArtists) }
                .flatMapLatest { rule ->
                    repository.autoAlbumIds(rule.newest, rule.mostPlayed).distinctUntilChanged().map { it to rule }
                }
                .collectLatest { (albumIds, rule) ->
                    applyBackup()
                    repository.reconcileAlbumDownloads(albumIds, rule.keepFavorites, rule.favoriteArtists)
                }
        }
        scope.launch {
            combine(repository.keptSmartPlaylists(), settings.musicLimitGb, syncsFinished.onStart { emit(Unit) }) { _, _, _ -> }
                // Not cancelled halfway: choosing the songs and removing the dropped ones belong together.
                .conflate()
                .collect {
                    applyBackup()
                    repository.reconcileSmartPlaylists()
                }
        }
        scope.launch {
            combine(settings.musicLimitGb, repository.musicLimitTrigger()) { limitGb, _ -> limitGb }
                // Each download queued by the plan changes the trigger once more; one plan for the whole batch.
                .debounce(LIMIT_DEBOUNCE_MS)
                // Not cancelled halfway: a plan removes entries and their files together.
                .conflate()
                .collect { limitGb ->
                    if (limitGb > 0) {
                        applyBackup()
                        repository.applyMusicLimit()
                    }
                }
        }
    }

    /** A failed apply must not end the automation; what waits is applied again with the next change of the library. */
    private suspend fun applyBackup() {
        try {
            userData.applyWaiting()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Backed-up user data not applied before the automatic downloads", e)
        }
    }

    override suspend fun onSyncFinished() {
        syncsFinished.tryEmit(Unit)
    }

    private companion object {
        const val TAG = "AutoDownloads"
        const val LIMIT_DEBOUNCE_MS = 2_000L
    }

    private data class AlbumRule(val newest: Int, val mostPlayed: Int, val keepFavorites: Boolean, val favoriteArtists: Boolean)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface AutoDownloadBindings {
    @Binds
    @IntoSet
    fun bindAutoDownloads(autoDownloads: AutoDownloads): LibraryChangeListener
}
