package de.kleinabersmart.earloft.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastFeedTest {

    private fun feed(keepUpdated: Boolean, lastRefreshAt: Long, failedRefreshes: Int = FEED_PROBLEM_AFTER, id: String = "f") =
        PodcastFeed(
            id = id, url = "https://example.org/feed", title = "Feed", author = "", description = "", imageUrl = null,
            autoDownload = false, lastRefreshAt = lastRefreshAt, failedRefreshes = failedRefreshes, keepUpdated = keepUpdated,
        )

    @Test
    fun `a paused subscription that was synced before shows no problem and is left out`() {
        val paused = feed(keepUpdated = false, lastRefreshAt = 1_000)

        assertFalse(paused.syncsWithOthers)
        assertFalse(paused.hasProblem)
    }

    @Test
    fun `a paused subscription that never got its first sync shows its problem and is synced`() {
        // review4 rest (A3): a restored protected feed without its login stayed empty without any hint.
        val restored = feed(keepUpdated = false, lastRefreshAt = 0)

        assertTrue(restored.syncsWithOthers)
        assertTrue(restored.hasProblem)
    }

    @Test
    fun `podcasts from the device never sync`() {
        assertFalse(feed(keepUpdated = true, lastRefreshAt = 0, id = "${LOCAL_PODCAST_PREFIX}x").syncsWithOthers)
        assertTrue(feed(keepUpdated = true, lastRefreshAt = 5).hasProblem)
    }
}
