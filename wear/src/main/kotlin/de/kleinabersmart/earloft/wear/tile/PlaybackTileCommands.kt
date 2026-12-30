package de.kleinabersmart.earloft.wear.tile

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.playback.EXTRA_OPEN_NOW_PLAYING
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import de.kleinabersmart.earloft.core.playback.startPlaybackFromBackground
import de.kleinabersmart.earloft.wear.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** The playback buttons of the tile; [id] is the ID of the clickable. */
internal enum class TileCommand(val id: String) {
    PLAY("play"),
    PAUSE("pause"),
    PREVIOUS("previous"),
    NEXT("next"),
    SKIP_BACK("skip_back"),
    SKIP_FORWARD("skip_forward"),
    ;

    companion object {
        fun of(id: String?): TileCommand? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Carries out a [TileCommand] on the watch's own player, also when the app and its service are not running. Called while the system waits
 * for the tile: it is bound to [PlaybackTileService] then, which is what allows the start of the playback service.
 */
internal class PlaybackTileCommands(
    private val playback: PlaybackConnection,
    private val updater: PlaybackTileUpdater,
    private val startPlayback: () -> Unit,
    private val openPlayer: () -> Unit,
) {
    // NEW_TASK: there is no activity to start from. An open app comes to the front in its own task.
    @SuppressLint("WearRecents")
    @Inject constructor(@ApplicationContext context: Context, playback: PlaybackConnection, updater: PlaybackTileUpdater) : this(
        playback = playback,
        updater = updater,
        startPlayback = { startPlaybackFromBackground(context) },
        openPlayer = {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_OPEN_NOW_PLAYING, true)
            context.startActivity(intent)
        },
    )

    /** Returns once the [updater] knows the outcome (or doesn't in time), so that the tile built afterwards shows it. */
    suspend fun run(command: TileCommand) = withContext(Dispatchers.Main.immediate) {
        // Observing keeps the player connected until the outcome is known.
        val observing = launch { playback.state.collect {} }
        try {
            // A service started for this command restores the last queue first.
            val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                playback.connected.first { it }
                playback.state.first { it.hasMedia }
            } != null
            if (!loaded) {
                // Not just slow: the player is there, and empty.
                if (playback.connected.value) updater.onNothingToResume()
                return@withContext
            }
            val before = updater.current()
            when (command) {
                TileCommand.PLAY -> play()
                TileCommand.PAUSE -> {
                    playback.pause()
                    updater.awaitReported { it?.isPlaying != true }
                }
                TileCommand.PREVIOUS -> {
                    playback.previous()
                    updater.awaitReported { it != before }
                }
                TileCommand.NEXT -> {
                    playback.next()
                    updater.awaitReported { it != before }
                }
                // At most the chapter changes; the tile doesn't show the position.
                TileCommand.SKIP_BACK -> playback.skipBack()
                TileCommand.SKIP_FORWARD -> playback.skipForward()
            }
        } finally {
            observing.cancel()
        }
    }

    private suspend fun play() {
        // The tile may be older than the player: already playing, or waiting for headphones.
        val before = playback.state.value
        val starts = !before.isPlaying && !before.outputSuppressed
        if (starts) {
            try {
                startPlayback()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Playback not allowed to start from the tile", e)
                return openPlayer()
            }
        }
        val outcome = withTimeoutOrNull(OUTCOME_TIMEOUT_MS) {
            // The state before the start may still tell of an earlier failure.
            playback.state.first { (!starts || it != before) && (it.isPlaying || it.outputSuppressed || it.playFailed) }
        }
        Log.i(TAG, "Play: playing=${outcome?.isPlaying} noOutput=${outcome?.outputSuppressed} failed=${outcome?.playFailed}")
        when {
            outcome == null -> Unit
            outcome.isPlaying -> updater.awaitReported { it?.isPlaying == true }
            else -> {
                if (outcome.outputSuppressed) updater.awaitReported { it?.needsOutput == true }
                // The now playing view says what is wrong and leads to the Bluetooth settings.
                openPlayer()
            }
        }
    }

    private companion object {
        const val TAG = "PlaybackTile"

        // The system waits ten seconds for the tile, and the report and the cover's color may take another 2.5 s. A cold start of the
        // service takes one to two seconds.
        const val LOAD_TIMEOUT_MS = 4_000L
        const val OUTCOME_TIMEOUT_MS = 3_000L
    }
}
