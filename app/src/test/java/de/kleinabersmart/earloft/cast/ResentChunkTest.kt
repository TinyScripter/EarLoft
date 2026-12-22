package de.kleinabersmart.earloft.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResentChunkTest {

    private fun queue(vararg titles: Pair<Int, String>) = titles.map { (uid, mediaId) -> RemoteTitle(uid, mediaId) }

    private val before = queue(1 to "a", 2 to "b")
    private val known = setOf<Any>(1, 2)
    private val chunk = listOf("c", "d", "e")

    @Test
    fun `a chunk has arrived once its titles show up under new item IDs`() {
        assertEquals(emptyList<Any>(), arrivedChunk(before, known, chunk))
        assertEquals(listOf<Any>(3, 4, 5), arrivedChunk(before + queue(3 to "c", 4 to "d", 5 to "e"), known, chunk))
        // A title the receiver held already under another item ID is not the chunk.
        assertEquals(emptyList<Any>(), arrivedChunk(queue(1 to "c", 2 to "b"), known, chunk))
    }

    @Test
    fun `of a chunk the receiver took twice the first copy counts as arrived`() {
        val both = before + queue(3 to "c", 4 to "d", 5 to "e", 6 to "c", 7 to "d", 8 to "e")

        assertEquals(listOf<Any>(3, 4, 5), arrivedChunk(both, known, chunk))
    }

    @Test
    fun `the second copy of a chunk sent twice is found after the first`() {
        val resent = ResentChunk(chunk, known + setOf(3, 4, 5))
        val once = before + queue(3 to "c", 4 to "d", 5 to "e")

        assertNull(resent.copyIn(once))
        assertEquals(5..7, resent.copyIn(once + queue(6 to "c", 7 to "d", 8 to "e")))
        // Titles removed before it meanwhile shift it.
        assertEquals(3..5, resent.copyIn(once.drop(2) + queue(6 to "c", 7 to "d", 8 to "e")))
    }

    @Test
    fun `titles the user added are no second copy`() {
        val resent = ResentChunk(chunk, known + setOf(3, 4, 5))
        val once = before + queue(3 to "c", 4 to "d", 5 to "e")

        // A single title of the chunk, the chunk in another order, or with something in between.
        assertNull(resent.copyIn(once + queue(6 to "d")))
        assertNull(resent.copyIn(once + queue(6 to "e", 7 to "d", 8 to "c")))
        assertNull(resent.copyIn(once + queue(6 to "c", 7 to "x", 8 to "d", 9 to "e")))
    }
}
