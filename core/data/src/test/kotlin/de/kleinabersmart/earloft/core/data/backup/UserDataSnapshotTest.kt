package de.kleinabersmart.earloft.core.data.backup

import de.kleinabersmart.earloft.core.database.entity.UserBookProgressEntity
import de.kleinabersmart.earloft.core.database.entity.UserDownloadExclusionEntity
import de.kleinabersmart.earloft.core.database.entity.UserSongKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UserDataSnapshotTest {

    private fun progress(finished: Boolean) = UserBookProgressEntity(
        serverId = "abs", remoteId = "li_1", positionMs = 60_000, durationMs = 60_000, finished = finished, speed = null,
        updatedAt = 1_000, dirty = false,
    )

    @Test
    fun `a restored finished book takes its last change as the time it was finished`() {
        // The backup knows no `finishedAt`; without it "Remove from Continue listening" would postpone deleting the downloads (review F39).
        assertEquals(1_000L, progress(finished = true).toMain(bookId = 7).finishedAt)
        assertNull(progress(finished = false).toMain(bookId = 7).finishedAt)
    }

    @Test
    fun `removed song downloads count as user data, are merged and mirrored as rows`() {
        val kaffee = UserDownloadExclusionEntity(UserSongKey("element of crime", "damals hinterm mond", 1, 2, "kaffee", 1991), 100)
        val mond = UserDownloadExclusionEntity(UserSongKey("element of crime", "damals hinterm mond", 1, 1, "damals", 1991), 200)
        val mine = UserDataSnapshot.ofUser(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), downloadExclusions = listOf(kaffee))
        val other = UserDataSnapshot.ofUser(
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), downloadExclusions = listOf(kaffee.copy(excludedAt = 1), mond),
        )

        assertFalse(mine.isEmpty)
        // Existing rows stay, missing ones are added.
        assertEquals(setOf(kaffee, mond), mine.plusMissing(other).downloadExclusions.values.toSet())
        val changes = mine.changesSince(other).downloadExclusions
        assertEquals(listOf(kaffee), changes.upserts)
        assertEquals(listOf(mond), changes.deletes)
    }
}
