package de.kleinabersmart.earloft.ui.spoken

import de.kleinabersmart.earloft.core.network.podcast.directory.DirectoryPodcast
import de.kleinabersmart.earloft.core.network.podcast.directory.feedKey
import de.kleinabersmart.earloft.core.network.podcast.directory.guidKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A directory hit or recommendation opens the subscription it is marked with, also one found by its `podcast:guid`. */
class DirectoryHitSubscriptionTest {

    private val subscribed = mapOf(
        feedKey("https://old.example/feed.xml") to "feed-1",
        guidKey("ABC-123") to "feed-1",
        feedKey("ardsounds:42") to "feed-2",
    )

    private fun hit(url: String, guid: String? = null, ardSounds: String? = null) =
        DirectoryPodcast("Title", "Author", url, null, emptySet(), ardSoundsUrl = ardSounds, podcastGuid = guid)

    @Test
    fun `a hit with the guid of a subscription under another address opens that subscription`() {
        val moved = hit("https://new.example/feed.xml", guid = "abc-123")

        assertTrue(moved.isSubscribed(subscribed))
        assertEquals("feed-1", moved.subscribedFeedId(subscribed))
    }

    @Test
    fun `address and ARD Sounds address count as before, anything else is not subscribed`() {
        assertEquals("feed-1", hit("https://old.example/feed.xml").subscribedFeedId(subscribed))
        assertEquals("feed-2", hit("https://ard.example/rss", ardSounds = "ardsounds:42").subscribedFeedId(subscribed))

        val other = hit("https://other.example/feed.xml", guid = "zzz")
        assertNull(other.subscribedFeedId(subscribed))
        assertFalse(other.isSubscribed(subscribed))
    }
}
