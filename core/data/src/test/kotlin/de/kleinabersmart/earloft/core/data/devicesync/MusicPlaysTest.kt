package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicPlaysTest {

    private val glosoli = UserSongKey("sigur ros", "takk", 1, 1, "glosoli", 2005)
    private val hoppipolla = UserSongKey("sigur ros", "takk", 1, 2, "hoppipolla", 2005)
    private val retagged = UserSongKey("sigur rós", "takk...", 1, 1, "glósóli", 2005)

    @Test
    fun `the same plays give the same record, each play once`() {
        val plays = listOf(KeyedPlay(hoppipolla, 300, 5), KeyedPlay(glosoli, 100, 7), KeyedPlay(hoppipolla, 200, 5), KeyedPlay(glosoli, 100, 7))

        val payload = MusicPlays.payload(plays)

        assertEquals(listOf("glosoli", "hoppipolla"), payload.songs.map { it.title })
        assertEquals(listOf(MusicPlay(0, 100, 7), MusicPlay(1, 200, 5), MusicPlay(1, 300, 5)), payload.plays)
        assertEquals(payload, MusicPlays.payload(plays.reversed()))
        assertEquals(plays.distinct().sortedBy { it.at }, MusicPlays.plays(payload))
    }

    @Test
    fun `the union keeps every play, a play in both keeps the preferred song`() {
        val record = MusicPlays.payload(listOf(KeyedPlay(glosoli, 100, 7), KeyedPlay(hoppipolla, 200, 5)))
        val here = MusicPlays.payload(listOf(KeyedPlay(retagged, 100, 7), KeyedPlay(hoppipolla, 300, 5)))

        val keepingRecord = MusicPlays.plays(MusicPlays.union(record, here))
        val keepingHere = MusicPlays.plays(MusicPlays.union(here, record))

        assertEquals(listOf(glosoli, hoppipolla, hoppipolla), keepingRecord.map { it.song })
        assertEquals(listOf(retagged, hoppipolla, hoppipolla), keepingHere.map { it.song })
        assertEquals(listOf(100L, 200L, 300L), keepingHere.map { it.at })
        // Nothing new: the record stays as it is.
        assertEquals(record, MusicPlays.union(record, MusicPlays.payload(listOf(KeyedPlay(retagged, 100, 7)))))
    }

    @Test
    fun `a play with the same start but another time listened is another play`() {
        val payload = MusicPlays.payload(listOf(KeyedPlay(glosoli, 100, 7), KeyedPlay(glosoli, 100, 8)))
        assertEquals(2, payload.plays.size)
    }

    @Test
    fun `months are UTC`() {
        assertEquals("2026-11", MusicPlays.monthOf(1_796_081_400_000L)) // 2026-11-30 23:30 UTC
        assertEquals("2026-12", MusicPlays.monthOf(1_796_083_200_000L)) // 2026-12-01 00:00 UTC
        assertEquals(1_796_083_200_000L to 1_798_761_600_000L, MusicPlays.rangeOf("2026-12"))
        assertNull(MusicPlays.rangeOf("december"))
    }

    @Test
    fun `entries naming no song are left out`() {
        val payload = MusicPlaysPayload(listOf(PlayedSong("a", "b", 1, 1, "c")), listOf(MusicPlay(0, 1, 1), MusicPlay(3, 2, 1)))
        assertEquals(listOf(1L), MusicPlays.plays(payload).map { it.at })
    }
}
