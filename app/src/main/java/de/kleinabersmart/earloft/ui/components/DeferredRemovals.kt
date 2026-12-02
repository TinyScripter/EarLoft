package de.kleinabersmart.earloft.ui.components

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.data.wear.WatchSpoken
import de.kleinabersmart.earloft.core.data.wear.WearSelectionRepository
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.FavoriteKind
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Removals waiting for their "Undo" snackbar (a song download, a heart: review5 P58, 8.12; something taken off the watch: review6
 * X74), noted on disk until they are carried out or undone. They lived only in the ViewModels: if the system ended the process while the snackbar showed, the download and
 * the heart stayed (review5 8.16 U5). What a previous process left is carried out at the next start ([applyLeftovers]); the
 * snackbar is gone by then, so there is nothing to undo anymore.
 *
 * Read once on creation, before any ViewModel notes something new: only entries of an earlier process count as leftovers.
 */
@Singleton
class DeferredRemovals internal constructor(
    private val prefs: SharedPreferences,
    private val removeDownload: suspend (songId: Long, requestStamp: Long) -> Unit,
    private val removeFavorite: suspend (kind: FavoriteKind, id: Long) -> Unit,
    private val removeFromWatch: suspend (target: WatchTarget) -> Unit,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        downloads: DownloadRepository,
        favorites: FavoritesRepository,
        watchSelections: WearSelectionRepository,
        watchSpoken: WatchSpoken,
    ) : this(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
        { songId, stamp -> downloads.removeSongsNotRequestedSince(listOf(songId), stamp) },
        { kind, id -> if (kind == FavoriteKind.SONG) favorites.setFavorite(id, false) else favorites.setCollectionFavorite(kind, id, false) },
        { target ->
            when (target) {
                is WatchTarget.Selection -> watchSelections.setSelected(target.kind, target.refId, selected = false)
                is WatchTarget.Spoken -> watchSpoken.setSelected(target.bookId, selected = false)
            }
        },
    )

    private val leftovers: Map<String, Long> = prefs.all.mapNotNull { (key, value) -> (value as? Long)?.let { key to it } }.toMap()
        .also { if (it.isNotEmpty()) prefs.edit(commit = true) { clear() } }

    fun noteDownload(songId: Long, requestStamp: Long) = note(downloadKey(songId), requestStamp)

    fun forgetDownload(songId: Long) = forget(downloadKey(songId))

    fun noteFavorite(kind: FavoriteKind, id: Long) = note(favoriteKey(kind, id), 0L)

    fun forgetFavorite(kind: FavoriteKind, id: Long) = forget(favoriteKey(kind, id))

    fun noteWatch(target: WatchTarget) = note(watchKey(target), 0L)

    fun forgetWatch(target: WatchTarget) = forget(watchKey(target))

    private fun note(key: String, value: Long) = prefs.edit { putLong(key, value) }

    private fun forget(key: String) = prefs.edit { remove(key) }

    /** Carries out what the previous process left waiting; one that fails stays undone (a download or heart too many). */
    suspend fun applyLeftovers() {
        for ((key, value) in leftovers) {
            try {
                val parts = key.split(SEPARATOR)
                when (parts.first()) {
                    DOWNLOAD -> parts.getOrNull(1)?.toLongOrNull()?.let { removeDownload(it, value) }
                    FAVORITE -> {
                        val kind = parts.getOrNull(1)?.let { name -> FavoriteKind.entries.firstOrNull { it.name == name } }
                        val id = parts.getOrNull(2)?.toLongOrNull()
                        if (kind != null && id != null) removeFavorite(kind, id)
                    }
                    WATCH -> watchTarget(parts)?.let { removeFromWatch(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Removal $key left by the previous process not carried out", e)
            }
        }
        if (leftovers.isNotEmpty()) Log.i(TAG, "Carried out ${leftovers.size} removals the previous process left waiting")
    }

    private companion object {
        const val TAG = "DeferredRemovals"
        const val PREFS = "deferred_removals"
        const val SEPARATOR = ':'
        const val DOWNLOAD = "download"
        const val FAVORITE = "favorite"

        const val WATCH = "watch"
        const val SPOKEN = "spoken"

        /** `watch:spoken:<bookId>` or `watch:<kind>:<refId>` (empty for the favorites). */
        fun watchKey(target: WatchTarget) = when (target) {
            is WatchTarget.Spoken -> "$WATCH$SEPARATOR$SPOKEN$SEPARATOR${target.bookId}"
            is WatchTarget.Selection -> "$WATCH$SEPARATOR${target.kind.name}$SEPARATOR${target.refId ?: ""}"
        }

        fun watchTarget(parts: List<String>): WatchTarget? {
            val id = parts.getOrNull(2)?.toLongOrNull()
            if (parts.getOrNull(1) == SPOKEN) return id?.let { WatchTarget.Spoken(it) }
            val kind = WearSelectionKind.entries.firstOrNull { it.name == parts.getOrNull(1) } ?: return null
            return WatchTarget.Selection(kind, id)
        }

        fun downloadKey(songId: Long) = "$DOWNLOAD$SEPARATOR$songId"
        fun favoriteKey(kind: FavoriteKind, id: Long) = "$FAVORITE$SEPARATOR${kind.name}$SEPARATOR$id"
    }
}
