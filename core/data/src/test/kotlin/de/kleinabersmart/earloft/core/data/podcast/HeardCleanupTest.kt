package de.kleinabersmart.earloft.core.data.podcast

import org.junit.Assert.assertEquals
import org.junit.Test

class HeardCleanupTest {

    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day

    /** Downloaded 10 days ago, played to the end [daysAgo] days ago. */
    private fun heard(id: Long, daysAgo: Long) = HeardDownload(id, finishedAt = now - daysAgo * day, downloadedAt = now - 10 * day)

    @Test
    fun `never keeps everything`() {
        assertEquals(emptyList<Long>(), expiredHeardDownloads(listOf(heard(1, 50)), PodcastSettings.DELETE_HEARD_NEVER, now))
    }

    @Test
    fun `immediately takes every episode finished after its download`() {
        assertEquals(listOf(1L, 2L), expiredHeardDownloads(listOf(heard(1, 1), heard(2, 5)), PodcastSettings.DELETE_HEARD_IMMEDIATELY, now))
    }

    @Test
    fun `immediately still waits as long as undo is offered`() {
        val justNow = HeardDownload(1, finishedAt = now - 10_000, downloadedAt = now - 10 * day)

        assertEquals(emptyList<Long>(), expiredHeardDownloads(listOf(justNow), PodcastSettings.DELETE_HEARD_IMMEDIATELY, now))
        assertEquals(listOf(1L), expiredHeardDownloads(listOf(justNow), PodcastSettings.DELETE_HEARD_IMMEDIATELY, now + HEARD_UNDO_GRACE_MS))
    }

    @Test
    fun `after n days only the old enough ones go`() {
        val list = listOf(heard(1, 1), heard(2, 3), heard(3, 4))

        assertEquals(listOf(2L, 3L), expiredHeardDownloads(list, 3, now))
    }

    @Test
    fun `an episode heard before it was downloaded stays until it is finished again`() {
        val downloadedLater = HeardDownload(1, finishedAt = now - 30 * day, downloadedAt = now - 2 * day)

        assertEquals(emptyList<Long>(), expiredHeardDownloads(listOf(downloadedLater), PodcastSettings.DELETE_HEARD_IMMEDIATELY, now))
        assertEquals(emptyList<Long>(), expiredHeardDownloads(listOf(downloadedLater), 3, now))
    }

    @Test
    fun `over the limit the episode played longest ago goes first, only until the rest fits`() {
        val list = listOf(heard(1, 2).copy(sizeBytes = 300), heard(2, 9).copy(sizeBytes = 300), heard(3, 5).copy(sizeBytes = 300))

        assertEquals(listOf(2L, 3L), heardDownloadsOverLimit(list, usedBytes = 1_000, targetBytes = 500, now = now))
        assertEquals(emptyList<Long>(), heardDownloadsOverLimit(list, usedBytes = 500, targetBytes = 500, now = now))
    }

    @Test
    fun `the limit spares an episode played just now and one downloaded again after it was played`() {
        val justNow = HeardDownload(1, finishedAt = now - 10_000, downloadedAt = now - 10 * day, sizeBytes = 300)
        val downloadedLater = HeardDownload(2, finishedAt = now - 30 * day, downloadedAt = now - 2 * day, sizeBytes = 300)
        val old = heard(3, 9).copy(sizeBytes = 300)

        assertEquals(listOf(3L), heardDownloadsOverLimit(listOf(justNow, downloadedLater, old), usedBytes = 2_000, targetBytes = 0, now = now))
    }
}
