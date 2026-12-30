package de.kleinabersmart.earloft.wear.tile

import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import javax.inject.Inject

/** The playback tile (Wear concept 18): controls the watch's own player and leads into the app. */
@AndroidEntryPoint
internal class PlaybackTileService : TileService() {

    @Inject lateinit var updater: PlaybackTileUpdater
    @Inject lateinit var commands: PlaybackTileCommands
    @Inject lateinit var colors: TileColors
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onTileRequest(requestParams: TileRequest): ListenableFuture<Tile> = scope.future {
        // A tap on one of the playback buttons.
        TileCommand.of(requestParams.currentState.lastClickableId)?.let { commands.run(it) }
        val playback = updater.current()
        val content = TileContent(
            playback = playback,
            seek = when {
                playback?.isSpoken != true -> SeekSteps.DEFAULT
                playback.isEpisode -> spokenSettings.podcastSeek.first()
                else -> spokenSettings.bookSeek.first()
            },
            seedColor = playback?.let { colors.of(it, onLate = updater::redraw) },
        )
        val layout = playbackTileLayout(this@PlaybackTileService, requestParams.scope, requestParams.deviceConfiguration, content)
        Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(Timeline.fromLayoutElement(layout))
            .build()
    }
}

/**
 * Never changes: the library adds a hash of the images itself. But it must not be empty: on Wear OS 3, which asks for the images
 * separately, the library otherwise doesn't recognize its own version and delivers none.
 */
private const val RESOURCES_VERSION = "1"
