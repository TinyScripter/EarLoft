package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class UpcomingEpisodesPlayerTest {

    private val played = mutableListOf<Long>()

    @Test
    fun `the session's queue shows the episodes after the current one, the player keeps only that one`() {
        val fake = FakePlayer(listOf(episodeFile(1)))
        val player = UpcomingEpisodesPlayer(fake, played::add)

        // The app's queue begins with the playing episode.
        player.upcoming = listOf(queued(1, "One"), queued(2, "Two"), queued(3, "Three"))

        assertEquals(listOf("book:1/0", "spoken:2", "spoken:3"), player.currentTimeline.mediaIds())
        assertEquals(1, player.mediaItemCount)
        assertFalse("no next button for the appended ones", player.hasNextMediaItem())
        assertEquals(0, player.currentMediaItemIndex)
        assertTrue(player.currentTimeline.getWindow(1, Timeline.Window()).mediaItem.isQueuedOnly)
    }

    @Test
    fun `music and books keep their own queue`() {
        val upcoming = listOf(queued(2, "Two"))
        for (items in listOf(listOf(song(1), song(2)), listOf(bookFile(5, 0), bookFile(5, 1)), listOf(episodeFile(1), song(3)))) {
            val player = UpcomingEpisodesPlayer(FakePlayer(items), played::add)
            player.upcoming = upcoming
            assertEquals(items.map { it.mediaId }, player.currentTimeline.mediaIds())
        }
    }

    @Test
    fun `a changed queue and a new episode reach the listeners with the appended episodes`() {
        val fake = FakePlayer(listOf(episodeFile(1)))
        val player = UpcomingEpisodesPlayer(fake, played::add)
        val reported = mutableListOf<List<String>>()
        var timelineEvents = 0
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                reported += timeline.mediaIds()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) timelineEvents++
            }
        })

        player.upcoming = listOf(queued(1, "One"), queued(2, "Two"))
        player.upcoming = listOf(queued(1, "One"), queued(2, "Two"))
        // The second episode plays: the player reports its new timeline before the app's queue has moved it to the front.
        fake.items = listOf(episodeFile(2))
        shadowOf(Looper.getMainLooper()).idle()
        player.upcoming = listOf(queued(2, "Two"))

        assertEquals(
            listOf(listOf("book:1/0", "spoken:2"), listOf("book:2/0", "spoken:1"), listOf("book:2/0")),
            reported,
        )
        assertEquals(3, timelineEvents)
    }

    @Test
    fun `other events pass through unchanged`() {
        val fake = FakePlayer(listOf(episodeFile(1)))
        val player = UpcomingEpisodesPlayer(fake, played::add)
        val playing = mutableListOf<Boolean>()
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing += playWhenReady
            }
        }
        player.addListener(listener)

        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        player.removeListener(listener)
        player.pause()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(true), playing)
    }

    @Test
    fun `choosing an appended episode plays it instead of seeking`() {
        val fake = FakePlayer(listOf(episodeFile(1)))
        val player = UpcomingEpisodesPlayer(fake, played::add)
        player.upcoming = listOf(queued(1, "One"), queued(2, "Two"), queued(3, "Three"))

        // Android Auto's queue: the index of the entry.
        player.seekToDefaultPosition(2)
        player.seekTo(1, 5_000)

        assertEquals(listOf(3L, 2L), played)
        assertEquals(0, fake.seeks)

        // The current episode itself is still sought.
        player.seekTo(0, 5_000)
        assertEquals(1, fake.seeks)
        assertEquals(listOf(3L, 2L), played)
    }

    @Test
    fun `the appended episodes carry their duration`() {
        val player = UpcomingEpisodesPlayer(FakePlayer(listOf(episodeFile(1))), played::add)
        player.upcoming = listOf(queued(2, "Two", durationMs = 1_800_000), queued(3, "Three"))

        val window = Timeline.Window()
        assertEquals(1_800_000L, player.currentTimeline.getWindow(1, window).durationMs)
        assertEquals(C.TIME_UNSET, player.currentTimeline.getWindow(2, window).durationMs)
        val period = player.currentTimeline.getPeriod(2, Timeline.Period(), true)
        assertEquals(2, period.windowIndex)
        assertEquals(2, player.currentTimeline.getIndexOfPeriod(period.uid!!))
    }

    private fun Timeline.mediaIds(): List<String> {
        val window = Timeline.Window()
        return (0 until windowCount).map { getWindow(it, window).mediaItem.mediaId }
    }

    private fun episodeFile(bookId: Long) = item(BookIds.mediaId(bookId, 0), MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)

    private fun bookFile(bookId: Long, track: Int) = item(BookIds.mediaId(bookId, track), MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)

    private fun song(id: Long) = item("song:$id", MediaMetadata.MEDIA_TYPE_MUSIC)

    private fun queued(bookId: Long, title: String, durationMs: Long? = null) = MediaItem.Builder()
        .setMediaId(MediaIds.spoken(bookId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setDurationMs(durationMs)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .build(),
        )
        .build()

    private fun item(mediaId: String, mediaType: Int) = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(MediaMetadata.Builder().setMediaType(mediaType).build())
        .build()

    /** Holds [items], the first one current; seeking only counts. */
    private class FakePlayer(items: List<MediaItem>) : SimpleBasePlayer(Looper.getMainLooper()) {
        var seeks = 0
        private var playWhenReady = false

        var items: List<MediaItem> = items
            set(value) {
                field = value
                invalidateState()
            }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAllCommands().remove(Player.COMMAND_SEEK_TO_NEXT).remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .build(),
            )
            .setPlaylist(items.mapIndexed { index, item -> MediaItemData.Builder("$index:${item.mediaId}").setMediaItem(item).build() })
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            seeks++
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            this.playWhenReady = playWhenReady
            return Futures.immediateVoidFuture()
        }
    }
}
