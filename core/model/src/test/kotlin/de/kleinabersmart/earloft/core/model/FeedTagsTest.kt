package de.kleinabersmart.earloft.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Tags of the subscriptions: stored form, filter, rename and remove. */
class FeedTagsTest {

    private fun feed(id: String, vararg tags: String) =
        PodcastFeed(id, "https://example.org/$id", id, "", "", null, autoDownload = false, lastRefreshAt = 0, tags = tags.toList())

    @Test
    fun `tags are trimmed, kept once ignoring case and sorted`() {
        assertEquals(listOf("Kids", "news now"), FeedTags.normalize(listOf("  news   now ", "Kids", "", "kids", "  ")))
    }

    @Test
    fun `encoded tags decode to the same list`() {
        val text = FeedTags.encode(listOf("News", "Kids"))

        assertEquals(listOf("Kids", "News"), FeedTags.decode(text))
        assertEquals(emptyList<String>(), FeedTags.decode(""))
        assertEquals("", FeedTags.encode(emptyList()))
    }

    @Test
    fun `all tags come from every subscription once`() {
        val feeds = listOf(feed("a", "News", "Kids"), feed("b", "news"), feed("c"))

        assertEquals(listOf("Kids", "News"), feeds.allTags())
    }

    @Test
    fun `the filter keeps the subscriptions with the tag ignoring case`() {
        val feeds = listOf(feed("a", "News", "Kids"), feed("b", "Kids"), feed("c"))

        assertEquals(listOf("a"), feeds.withTag("news").map { it.id })
        assertEquals(listOf("a", "b"), feeds.withTag("Kids").map { it.id })
        assertEquals(feeds, feeds.withTag(null))
    }

    @Test
    fun `renaming merges into an existing tag and removing drops it`() {
        val tags = listOf("Kids", "News")

        assertEquals(listOf("Kids", "World"), renameTag(tags, "news", "World"))
        assertEquals(listOf("Kids"), renameTag(tags, "News", "kids"))
        assertEquals(listOf("Kids"), renameTag(tags, "News", null))
        assertSame(tags, renameTag(tags, "Sports", "Games"))
    }
}
