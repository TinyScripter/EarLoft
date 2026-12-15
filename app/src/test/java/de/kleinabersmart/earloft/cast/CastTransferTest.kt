package de.kleinabersmart.earloft.cast

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlayerTransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What goes back to the phone after "Stop casting": after a rejoin, and for a queue started with shuffle while casting. */
@RunWith(RobolectricTestRunner::class)
class CastTransferTest {

    private fun fromReceiver(mediaId: String) = MediaItem.Builder().setMediaId(mediaId).build()

    private fun onPhone(mediaId: String) = MediaItem.Builder().setMediaId(mediaId).setUri("https://example.org/$mediaId").build()

    private fun state(items: List<MediaItem>, index: Int) =
        PlayerTransferState.Builder().setMediaItems(items).setCurrentMediaItemIndex(index).setCurrentPosition(90_000).build()

    @Test
    fun `episodes without an address on the phone are rebuilt and keep their position`() {
        val back = state(listOf(fromReceiver("book:42/0"), fromReceiver("book:42/1")), index = 1)
            .playableOnPhone { items -> items.map { onPhone(it.mediaId) } }

        assertEquals(listOf("book:42/0", "book:42/1"), back.mediaItems.map { it.mediaId })
        assertEquals("https://example.org/book:42/1", back.mediaItems[1].localConfiguration?.uri.toString())
        assertEquals(1, back.currentMediaItemIndex)
        assertEquals(90_000L, back.currentPosition)
    }

    @Test
    fun `what cannot be rebuilt is dropped and the next one plays from the start`() {
        val items = listOf(onPhone("song:1"), fromReceiver("book:99/0"), fromReceiver("book:42/0"))
        val back = state(items, index = 1)
            .playableOnPhone { list -> list.map { if (it.mediaId == "book:42/0") onPhone(it.mediaId) else it } }

        assertEquals(listOf("song:1", "book:42/0"), back.mediaItems.map { it.mediaId })
        assertEquals(1, back.currentMediaItemIndex)
        assertEquals(0L, back.currentPosition)
    }

    @Test
    fun `nothing playable leaves an empty queue`() {
        val back = state(listOf(fromReceiver("book:99/0")), index = 0).playableOnPhone { it }

        assertEquals(emptyList<MediaItem>(), back.mediaItems)
        assertEquals(C.INDEX_UNSET, back.currentMediaItemIndex)
    }

    @Test
    fun `a queue started with shuffle while casting is kept in list order with shuffle on`() {
        // C3: sent shuffled (window and held-back titles), the current title third in list order.
        val listOrder = listOf("song:1", "song:2", "song:3", "song:4").map(::fromReceiver)
        val sent = state(listOf("song:3", "song:1", "song:4", "song:2").map(::fromReceiver), index = 0)

        val kept = sentWithOrder(sent, listOrder)

        assertEquals(listOf("song:1", "song:2", "song:3", "song:4"), kept.mediaItems.map { it.mediaId })
        assertEquals(2, kept.currentMediaItemIndex)
        assertEquals(90_000L, kept.currentPosition)
        assertTrue(kept.shuffleModeEnabled)
    }

    @Test
    fun `a queue started without shuffle or by another start stays as it was sent`() {
        val sent = state(listOf("song:3", "song:1").map(::fromReceiver), index = 1)

        assertSame(sent, sentWithOrder(sent, startedOrder = null))
        // A shuffled start that never went out (the same queue again only seeks) doesn't apply to the next queue.
        assertSame(sent, sentWithOrder(sent, listOf("song:1", "song:2", "song:3").map(::fromReceiver)))
        assertFalse(sent.shuffleModeEnabled)
    }
}
