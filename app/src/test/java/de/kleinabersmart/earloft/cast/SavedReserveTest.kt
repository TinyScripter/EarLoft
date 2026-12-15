package de.kleinabersmart.earloft.cast

import de.kleinabersmart.earloft.core.playback.QueueReserve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The titles held back from the cast receiver as [CastRejoin] stores them for a rejoin after a restart. */
@RunWith(RobolectricTestRunner::class)
class SavedReserveTest {

    @Test
    fun `a reserve comes back as it was stored`() {
        val saved = SavedReserve(QueueReserve.Snapshot(before = listOf("song:1", "song:2"), after = listOf("album:7/song:3#4")))

        assertEquals(saved, SavedReserve.decode(saved.encode()))
    }

    @Test
    fun `the rotation of repeat all and the list order of shuffle come back too`() {
        val saved = SavedReserve(
            QueueReserve.Snapshot(before = emptyList(), after = listOf("song:1", "song:2"), listStart = "song:1", rotated = true, rotatedBy = 5),
            listOrder = listOf("song:2", "song:1", "song:3"),
        )

        assertEquals(saved, SavedReserve.decode(saved.encode()))
    }

    @Test
    fun `something unreadable is no reserve`() {
        assertNull(SavedReserve.decode("{\"before\":[]}"))
        assertNull(SavedReserve.decode("not json"))
    }
}
