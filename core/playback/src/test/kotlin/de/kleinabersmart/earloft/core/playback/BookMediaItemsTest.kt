package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import de.kleinabersmart.earloft.core.data.spoken.PreparedBook
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookTimeline
import de.kleinabersmart.earloft.core.model.BookTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BookMediaItemsTest {

    private val feedAddress = "https://feeds.example.org/private/s3cr3t/episode.mp3"

    private fun episode(id: Long) = PreparedBook(
        book = Book(id = id, serverId = "feed", kind = BookKind.EPISODE, title = "Episode", author = "Show", durationMs = 60_000, remoteId = "e1"),
        timeline = BookTimeline(60_000, listOf(BookTrack(0, "f0", 0, 60_000, mimeType = "audio/mpeg")), emptyList()),
        trackUrls = listOf(feedAddress),
        startPositionMs = 0,
        resumedFromServer = false,
        speed = 1f,
        castUrls = listOf(feedAddress),
        castCoverUrl = "https://feeds.example.org/cover.jpg",
    )

    @Test
    fun `cast address stays out of the metadata other controllers see`() {
        val item = episode(31).toMediaItems().single()
        val extras = item.mediaMetadata.extras!!

        // Any value of any type: only the deprecated untyped getter reads them all.
        @Suppress("DEPRECATION")
        assertFalse(extras.keySet().any { extras.get(it).toString().contains("s3cr3t") })
        assertEquals(feedAddress, item.spokenCastSource?.url)
        assertEquals("audio/mpeg", item.spokenCastSource?.mimeType)
    }

    @Test
    fun `item that came back through a controller still finds its cast address`() {
        val item = episode(32).toMediaItems().single()
        val version = MediaLibraryInfo.INTERFACE_VERSION
        val returned = MediaItem.fromBundle(item.toBundle(version), version)

        assertEquals(feedAddress, returned.spokenCastSource?.url)
    }

    /** Records what it was asked and answers [castable]. */
    private class AskingFactory(private val castable: Boolean) : SessionPlayerFactory {
        var asked: Pair<List<MediaItem>, Int>? = null

        override fun create(context: Context, localPlayer: ExoPlayer) = localPlayer

        override fun canPlaySpoken(items: List<MediaItem>, startIndex: Int): Boolean {
            asked = items to startIndex
            return castable
        }
    }

    private fun book(id: Long, startPositionMs: Long) = PreparedBook(
        book = Book(id = id, serverId = "local", kind = BookKind.BOOK, title = "Book", author = "A", durationMs = 90_000, remoteId = "b"),
        timeline = BookTimeline(
            90_000,
            listOf(BookTrack(0, "f0", 0, 30_000, mimeType = "audio/x-ms-wma"), BookTrack(1, "f1", 30_000, 60_000, mimeType = "audio/x-ms-wma")),
            emptyList(),
        ),
        trackUrls = listOf("content://media/1", "content://media/2"),
        startPositionMs = startPositionMs,
        resumedFromServer = false,
        speed = 1f,
        castUrls = listOf("content://media/1", "content://media/2"),
        castCoverUrl = null,
    )

    @Test
    fun `the cast check gets the file at the saved position, with its cast source known`() {
        val factory = AskingFactory(castable = false)

        assertFalse(factory.canPlay(book(41, startPositionMs = 45_000)))

        val items = factory.asked!!.first
        val startIndex = factory.asked!!.second
        assertEquals(1, startIndex)
        assertEquals("content://media/2", items[startIndex].spokenCastSource?.url)
        assertEquals("audio/x-ms-wma", items[startIndex].spokenCastSource?.mimeType)
    }

    @Test
    fun `a chosen start position beats the saved one`() {
        val factory = AskingFactory(castable = true)

        assertTrue(factory.canPlay(book(42, startPositionMs = 45_000), startPositionMs = 10_000))
        assertEquals(0, factory.asked!!.second)
    }

    @Test
    fun `without a factory every book can play`() {
        assertTrue((null as SessionPlayerFactory?).canPlay(book(43, startPositionMs = 0)))
    }

    @Test
    fun `cast address set by a controller in the extras is ignored`() {
        val foreign = MediaItem.Builder()
            .setMediaId(BookIds.mediaId(9_999, 0))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setExtras(Bundle().apply { putString("de.kleinabersmart.earloft.CAST_URL", "https://evil.example.org/a.mp3") })
                    .build(),
            )
            .build()

        assertNull(foreign.spokenCastSource)
    }
}
