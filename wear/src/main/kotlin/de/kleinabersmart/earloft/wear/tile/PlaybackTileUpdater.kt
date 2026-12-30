package de.kleinabersmart.earloft.wear.tile

import android.content.Context
import androidx.wear.tiles.TileService
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.flow.restartOnError
import de.kleinabersmart.earloft.core.playback.NowPlaying
import de.kleinabersmart.earloft.core.playback.NowPlayingObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds what the playback tile shows and has the system draw it anew when it changes. The playback service reports to it even when
 * the app isn't open; the last state stays after the service has ended and survives the process ([TilePlaybackStore]).
 */
@Singleton
internal class PlaybackTileUpdater(
    private val store: TilePlaybackStore,
    scope: CoroutineScope,
    /** Asks the system to fetch the tile again. */
    private val requestUpdate: () -> Unit,
) : NowPlayingObserver {

    @Inject constructor(
        @ApplicationContext context: Context,
        store: TilePlaybackStore,
        @ApplicationScope scope: CoroutineScope,
    ) : this(store, scope, requestUpdate = { TileService.getUpdater(context).requestUpdate(PlaybackTileService::class.java) })

    /** Reported in this process; `playback` is `null` once there is nothing left to resume. */
    private data class Reported(val playback: TilePlayback?)

    private val reported = MutableStateFlow<Reported?>(null)
    private val restored = scope.async(start = CoroutineStart.LAZY) { store.load() }

    init {
        @OptIn(FlowPreview::class)
        reported.filterNotNull()
            // A title change reports several times in a row (new item, buffering, playing).
            .debounce(UPDATE_THROTTLE_MS)
            .onEach {
                store.save(it.playback)
                requestUpdate()
            }
            .restartOnError(TAG, "Playback tile update")
            .launchIn(scope)
    }

    suspend fun current(): TilePlayback? {
        reported.value?.let { return it.playback }
        val saved = restored.await()
        // Whatever the service reported while loading takes precedence.
        return reported.value.let { if (it != null) it.playback else saved }
    }

    /** Waits until the playback service has reported a state that fulfills [expected] and has settled, but not longer than a moment. */
    @OptIn(FlowPreview::class)
    suspend fun awaitReported(expected: (TilePlayback?) -> Boolean) {
        withTimeoutOrNull(REPORT_TIMEOUT_MS) { reported.filterNotNull().debounce(SETTLE_MS).first { expected(it.playback) } }
    }

    override fun onNowPlayingChanged(nowPlaying: NowPlaying?) {
        reported.update { previous ->
            if (nowPlaying == null) {
                // Service ended or queue emptied: the last item stays, paused.
                previous?.copy(playback = previous.playback?.copy(isPlaying = false, needsOutput = false))
            } else {
                val playback = nowPlaying.toTilePlayback()
                // Still waiting for headphones as long as the same item doesn't play.
                val waiting = previous?.playback?.let { it.needsOutput && it.copy(needsOutput = false) == playback } ?: false
                Reported(playback.copy(needsOutput = waiting))
            }
        }
    }

    /** "Play" waits for headphones. */
    fun onOutputMissing() = reported.update { it?.copy(playback = it.playback?.copy(isPlaying = false, needsOutput = true)) }

    /** "Play" found nothing to resume, e.g. because the phone has removed it from the watch. */
    fun onNothingToResume() {
        reported.value = Reported(null)
    }

    private companion object {
        const val TAG = "PlaybackTileUpdater"
        const val UPDATE_THROTTLE_MS = 250L
        const val SETTLE_MS = 100L
        const val REPORT_TIMEOUT_MS = 1_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface PlaybackTileModule {
    @Binds
    @IntoSet
    fun bindNowPlayingObserver(updater: PlaybackTileUpdater): NowPlayingObserver
}
