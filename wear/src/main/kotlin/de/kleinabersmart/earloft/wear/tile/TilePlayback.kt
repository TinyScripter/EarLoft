package de.kleinabersmart.earloft.wear.tile

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.playback.NowPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** What the playback tile shows (Wear concept 18): the current or last played item of the watch's own player. */
@Serializable
internal data class TilePlayback(
    val title: String,
    /** The artist, author or podcast. */
    val artist: String,
    val albumId: Long? = null,
    val bookId: Long? = null,
    val isEpisode: Boolean = false,
    /** The current chapter of a book or episode. */
    val chapter: String? = null,
    val isPlaying: Boolean = false,
    /** Waits for headphones: the tile says so instead of seeming to do nothing. */
    val needsOutput: Boolean = false,
) {
    val isSpoken: Boolean get() = bookId != null
}

internal fun NowPlaying.toTilePlayback() = TilePlayback(
    title = title,
    artist = artist,
    albumId = albumId,
    bookId = bookId,
    isEpisode = isEpisode,
    chapter = chapter,
    // Otherwise the tile would offer "Play" between two songs, and the system draws it anew only half a minute later.
    isPlaying = isPlaying || isLoading,
    needsOutput = waitsForOutput,
)

/**
 * The tile's last state beyond the end of the process, always paused. Its IDs belong to the main database it was saved with; after
 * the database was created anew they would mean another album or book, so the state is dropped then (as for the phone's widgets).
 */
@Singleton
internal class TilePlaybackStore(private val context: Context, private val databaseId: suspend () -> String?) {

    @Inject constructor(@ApplicationContext context: Context, backup: UserDataBackup) : this(context, backup::databaseId)

    @Serializable
    private data class Saved(val playback: TilePlayback, val databaseId: String?)

    private val prefs by lazy { context.getSharedPreferences("playback_tile", Context.MODE_PRIVATE) }

    suspend fun load(): TilePlayback? {
        val currentDatabase = databaseId()
        return withContext(Dispatchers.IO) {
            val saved = prefs.getString(KEY_STATE, null)?.let { text ->
                try {
                    json.decodeFromString<Saved>(text)
                } catch (e: SerializationException) {
                    Log.w(TAG, "Tile state not readable", e)
                    null
                }
            }
            saved?.takeIf { it.databaseId == currentDatabase }?.playback
        }
    }

    suspend fun save(playback: TilePlayback?) {
        val currentDatabase = databaseId()
        withContext(Dispatchers.IO) {
            val text = playback?.let { json.encodeToString(Saved(it.copy(isPlaying = false, needsOutput = false), currentDatabase)) }
            prefs.edit { if (text == null) remove(KEY_STATE) else putString(KEY_STATE, text) }
        }
    }

    private companion object {
        const val TAG = "TilePlaybackStore"
        const val KEY_STATE = "state"
        val json = Json { ignoreUnknownKeys = true }
    }
}
