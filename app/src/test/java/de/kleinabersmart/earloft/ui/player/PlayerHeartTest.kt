package de.kleinabersmart.earloft.ui.player

import androidx.compose.runtime.mutableStateOf
import de.kleinabersmart.earloft.ui.components.CollectionFavoritesController
import org.junit.Assert.assertEquals
import org.junit.Test

/** The heart in the player removes a song like the lists do: with "Undo", only once the snackbar is over (review6 X42). */
class PlayerHeartTest {

    private val calls = mutableListOf<String>()
    private val pending = mutableStateOf(emptySet<Long>())
    private val favorites = CollectionFavoritesController(
        albums = mutableStateOf(emptySet()),
        artists = mutableStateOf(emptySet()),
        toggle = { _, _, _ -> calls += "collection" },
        pendingSongRemovals = pending,
        removeSongFavorite = { songId, title -> calls += "remove $songId $title" },
        keepSongFavorite = { songId -> calls += "keep $songId" },
    )

    private fun tap(isFavorite: Boolean, favorites: CollectionFavoritesController? = this.favorites) =
        tapPlayerHeart(7, "Song", isFavorite, favorites) { calls += "toggle" }

    @Test
    fun `removing the heart waits for the snackbar like in the lists`() {
        tap(isFavorite = true)
        assertEquals(listOf("remove 7 Song"), calls)
    }

    @Test
    fun `tapping again while the removal waits keeps the heart`() {
        pending.value = setOf(7)
        tap(isFavorite = true)
        assertEquals(listOf("keep 7"), calls)
    }

    @Test
    fun `adding the heart, or any tap without the favorites of the screen, goes straight to the player`() {
        tap(isFavorite = false)
        tap(isFavorite = true, favorites = null)
        assertEquals(listOf("toggle", "toggle"), calls)
    }
}
