package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.data.backup.backedUpSource
import de.kleinabersmart.earloft.core.data.backup.restoredDays
import de.kleinabersmart.earloft.core.data.backup.restoredStats
import de.kleinabersmart.earloft.core.data.backup.withoutOwnShareDaysKnownHere
import de.kleinabersmart.earloft.core.data.backup.withoutOwnShareKnownHere
import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.BookKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ListeningSharesTest {

    private fun stat(
        group: String,
        item: String,
        ms: Long,
        at: Long,
        source: String = ListeningStatEntity.SOURCE_APP,
        title: String = "Podcast",
        kind: BookKind = BookKind.EPISODE,
    ) = ListeningStatEntity(
        source = source, kind = kind, groupKey = group, groupTitle = title, itemKey = item, itemTitle = "Episode $item", listenedMs = ms,
        lastListenedAt = at,
    )

    @Test
    fun `listening time is shared per device and podcast`() {
        val stats = listOf(
            stat("https://a.org/feed", "g1", 1_000, 10, title = "Old title"),
            stat("http://a.org/feed", "g1", 500, 0, source = ListeningStatEntity.SOURCE_IMPORTED),
            stat("https://a.org/feed", "g2", 2_000, 20, title = "New title"),
            stat("https://a.org/feed", "g1", 4_000, 30, source = ListeningStatEntity.deviceSource("other")),
            stat("local:folder", "file.mp3", 9_000, 40),
            stat("server", "book", 9_000, 40, kind = BookKind.BOOK),
        )
        val days = listOf(
            ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 3_000, 200),
            ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 4_000, 0, ListeningStatEntity.deviceSource("other")),
        )

        val shares = listeningShares(stats, days, "me").associateBy { it.deviceId }

        assertEquals(setOf("me", "other"), shares.keys)
        val mine = shares.getValue("me")
        assertEquals("//a.org/feed", mine.feedKey)
        assertEquals(
            ListeningPayload("New title", listOf(ListeningItem("g1", "Episode g1", 1_500, 10), ListeningItem("g2", "Episode g2", 2_000, 20)), listOf(ListeningDay(100, 3_000, 200))),
            mine.payload,
        )
        assertEquals(20L, mine.lastListenedAt)
        assertEquals(4_000L, shares.getValue("other").payload.items.single().ms)
    }

    @Test
    fun `rows written from a share give the same share back`() {
        val payload = ListeningPayload("A", listOf(ListeningItem("g1", "One", 1_000, 10), ListeningItem("g2", "Two", 2_000, 0)), listOf(ListeningDay(5, 3_000, 7)))
        val (stats, days) = listeningRows(payload, "https://a.org/feed", ListeningStatEntity.deviceSource("other"))

        val share = listeningShares(stats, days, "me").single()

        assertEquals("other", share.deviceId)
        assertEquals(payload, share.payload)
    }

    @Test
    fun `a backup restored on another installation is the old device's share`() {
        val backedUp = listOf(
            stat("https://a.org/feed", "g1", 1_000, 10).let { it.copy(source = backedUpSource(it.source, "old")) },
            stat("https://a.org/feed", "g1", 500, 0, source = ListeningStatEntity.SOURCE_IMPORTED).let { it.copy(source = backedUpSource(it.source, "old")) },
            stat("https://a.org/feed", "g2", 700, 5, source = ListeningStatEntity.deviceSource("third")),
            // From before user.db version 23: no device known.
            stat("https://b.org/feed", "g3", 300, 3),
        )
        val days = listOf(ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 1_000, 0, backedUpSource(ListeningStatEntity.SOURCE_APP, "old")))

        val restored = restoredStats(backedUp, "new")

        assertEquals(
            setOf(Triple(ListeningStatEntity.deviceSource("old"), "g1", 1_500L), Triple(ListeningStatEntity.deviceSource("third"), "g2", 700L), Triple("app", "g3", 300L)),
            restored.map { Triple(it.source, it.itemKey, it.listenedMs) }.toSet(),
        )
        assertEquals(ListeningStatEntity.deviceSource("old"), restoredDays(days, "new").single().source)
        val shares = listeningShares(restored, restoredDays(days, "new"), "new").map { it.deviceId }.toSet()
        assertEquals(setOf("old", "third", "new"), shares)

        // Restored on the same installation, counted and imported stay apart.
        assertEquals(setOf("app", "imported"), restoredStats(backedUp.take(2), "old").map { it.source }.toSet())
    }

    @Test
    fun `the full backup of another device brings this device's own share back as its own, not as a second one`() {
        // The tablet holds the phone's numbers as `device:phone`; its backup, restored on the phone, must not add them to its own.
        val backupOfTablet = listOf(
            stat("https://a.org/feed", "g1", 1_000, 10, source = ListeningStatEntity.deviceSource("phone")),
            stat("https://a.org/feed", "g2", 700, 5, source = backedUpSource(ListeningStatEntity.SOURCE_APP, "tablet")),
        )
        val days = listOf(ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 1_000, 0, ListeningStatEntity.deviceSource("phone")))

        val restored = restoredStats(backupOfTablet, "phone")

        assertEquals(
            setOf(Triple(ListeningStatEntity.SOURCE_APP, "g1", 1_000L), Triple(ListeningStatEntity.deviceSource("tablet"), "g2", 700L)),
            restored.map { Triple(it.source, it.itemKey, it.listenedMs) }.toSet(),
        )
        assertEquals(ListeningStatEntity.SOURCE_APP, restoredDays(days, "phone").single().source)
        assertEquals(setOf("phone", "tablet"), listeningShares(restored, restoredDays(days, "phone"), "phone").map { it.deviceId }.toSet())
    }

    @Test
    fun `this device's own share from another device's backup does not add to what was imported here`() {
        // The tablet's copy of the phone's share holds the imported time too; the phone has the entry and the day only as imported.
        val backupOfTablet = listOf(
            stat("https://a.org/feed", "g1", 1_500, 10, source = ListeningStatEntity.deviceSource("phone")),
            stat("https://a.org/feed", "g2", 700, 5, source = ListeningStatEntity.deviceSource("phone")),
        )
        val here = listOf(stat("https://a.org/feed", "g1", 1_500, 10, source = ListeningStatEntity.SOURCE_IMPORTED))
        val days = listOf(ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 1_500, 0, ListeningStatEntity.deviceSource("phone")))
        val daysHere = listOf(ListeningDayEntity(100, BookKind.EPISODE, "https://a.org/feed", 1_500, 0, ListeningStatEntity.SOURCE_IMPORTED))

        val restored = restoredStats(withoutOwnShareKnownHere(backupOfTablet, here, "phone"), "phone")

        assertEquals(listOf("g2"), restored.map { it.itemKey })
        assertEquals(emptyList<ListeningDayEntity>(), withoutOwnShareDaysKnownHere(days, daysHere, "phone"))
        // Another device's share stays whatever this one has.
        val tablet = listOf(stat("https://a.org/feed", "g1", 900, 10, source = ListeningStatEntity.deviceSource("tablet")))
        assertEquals(tablet, withoutOwnShareKnownHere(tablet, here, "phone"))
    }
}
