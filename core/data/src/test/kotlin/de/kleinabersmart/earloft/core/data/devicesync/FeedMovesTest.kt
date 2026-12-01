package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FeedMovesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val moves = DataStoreFeedMoves(context)

    /** The preferences file outlives a test within the process. */
    @Before
    fun clear() = runTest {
        context.deviceSyncDataStore.edit { it.clear() }
    }

    private fun key(url: String) = SyncKeys.feedKey(url)

    @Test
    fun `a move is found under the new address`() = runTest {
        moves.record("https://a.example/feed", "https://b.example/feed", now = 1_000)

        assertEquals(mapOf(key("https://b.example/feed") to listOf("https://a.example/feed")), moves.previousUrls())
    }

    @Test
    fun `a move of a moved subscription keeps its history, the oldest are forgotten`() = runTest {
        val urls = (0..6).map { "https://host$it.example/feed" }
        urls.zipWithNext().forEach { (old, new) -> moves.record(old, new, now = 1_000) }

        val previous = moves.previousUrls()
        assertEquals(listOf(key(urls.last())), previous.keys.toList())
        assertEquals(urls.subList(2, 6), previous.getValue(key(urls.last())))
    }

    @Test
    fun `http to https of the same address is no move`() = runTest {
        moves.record("http://a.example/feed", "https://a.example/feed", now = 1_000)

        assertEquals(emptyMap<String, List<String>>(), moves.previousUrls())
    }

    @Test
    fun `old moves are forgotten`() = runTest {
        moves.record("https://a.example/feed", "https://b.example/feed", now = 1_000)
        moves.record("https://c.example/feed", "https://d.example/feed", now = 1_000 + FeedMoves.TTL_MS + 1)

        assertEquals(listOf(key("https://d.example/feed")), moves.previousUrls().keys.toList())
    }
}
