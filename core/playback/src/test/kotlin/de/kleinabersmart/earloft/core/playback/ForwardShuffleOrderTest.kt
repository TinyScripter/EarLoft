package de.kleinabersmart.earloft.core.playback

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ForwardShuffleOrderTest {

    private lateinit var player: ExoPlayer
    private lateinit var arranger: ShuffleArranger

    /** Smart shuffle's answer; `null` (the default here) is plain random. */
    private var smart: SmartShuffleOrder<MediaItem>? = null
    private var ready = true
    private val asked = mutableListOf<Int>()

    /** The order a restored queue was saved with ([QueuePersistence.takeRestoredOrder]). */
    private var restored: IntArray? = null

    @Before
    fun setUp() {
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        // As in the PlaybackService.
        arranger = ShuffleArranger(
            player,
            smartOrder = { items, start -> asked += items.size; smart?.invoke(items, start) },
            isReady = { ready },
            random = Random(7),
            restoredOrder = { _, _ -> restored.also { restored = null } },
        )
        arranger.attach()
    }

    /** A smart order that is easy to recognize: the start title, then all others from the end of the list backwards. */
    private val backwards: SmartShuffleOrder<MediaItem> = { items, start -> (listOf(start) + (items.indices - start).reversed()).toIntArray() }

    @After
    fun tearDown() = player.release()

    private fun songs(range: IntRange) = range.map { MediaItem.Builder().setMediaId("song$it").setUri("https://example.org/$it.mp3").build() }

    /** Song ids from the current title on in playback order, as with "repeat off". */
    private fun playOrder(): List<String> {
        val timeline = player.currentTimeline
        val ids = mutableListOf<String>()
        var index = player.currentMediaItemIndex
        while (index != C.INDEX_UNSET) {
            ids += player.getMediaItemAt(index).mediaId
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        return ids
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `shuffle with repeat off plays every title exactly once from the chosen start`() {
        player.shuffleModeEnabled = true
        repeat(20) { start ->
            player.setMediaItems(songs(0 until 12), start % 12, 0)
            idle()

            val order = playOrder()

            assertEquals("song${start % 12}", order.first())
            assertEquals((0 until 12).map { "song$it" }.toSet(), order.toSet())
            assertEquals(12, order.size)
        }
    }

    @Test
    fun `turning shuffle on in the middle of a queue keeps everything else ahead`() {
        player.setMediaItems(songs(0 until 12), 0, 0)
        player.seekTo(8, 0)
        player.shuffleModeEnabled = true
        idle()

        val order = playOrder()

        assertEquals("song8", order.first())
        assertEquals(12, order.toSet().size)
    }

    @Test
    fun `play next follows the current title and added titles still play`() {
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 12), 3, 0)
        idle()
        // Half of the queue played.
        repeat(6) { player.seekToNextMediaItem() }
        val played = playOrder().first()

        player.addMediaItems(player.currentMediaItemIndex + 1, songs(100..101))
        player.addMediaItems(songs(200..209))
        idle()
        val order = playOrder()

        assertEquals(listOf(played, "song100", "song101"), order.take(3))
        // The 6 titles not yet played, the 2 next and the 10 added at the end.
        assertEquals(1 + 5 + 2 + 10, order.size)
        // "Add to queue" comes after everything still to play, shuffled among itself.
        assertEquals((200..209).map { "song$it" }.toSet(), order.takeLast(10).toSet())
    }

    @Test
    fun `add to queue goes to the end of the playback order also when the current title is the last of the list`() {
        // As in the PlaybackService: the session talks to this player.
        val session = SpokenAwarePlayer(player).apply { appendToEnd = arranger::appendingToEnd }
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 6), 5, 0)
        idle()
        assertEquals(5, player.currentMediaItemIndex)

        session.addMediaItems(songs(200..202))
        session.addMediaItem(songs(300..300).single())
        idle()
        val order = playOrder()

        assertEquals("song5", order.first())
        assertEquals((0 until 5).map { "song$it" }.toSet(), order.subList(1, 6).toSet())
        assertEquals(((200..202) + 300).map { "song$it" }.toSet(), order.takeLast(4).toSet())

        // "Play next" at the same place still follows the current title.
        session.addMediaItems(player.currentMediaItemIndex + 1, songs(100..100))
        idle()
        assertEquals(listOf("song5", "song100"), playOrder().take(2))
    }

    @Test
    fun `with shuffle the endless mix is added behind the last title of the playback order and all of it plays`() {
        val mix = (100L..103L).map { Song(it, "Song $it", "Artist", albumId = 1, albumTitle = "Album", durationMs = 1000, discNumber = 1, trackNumber = 1, isFavorite = false) }
        EndlessMix(player, isEnabled = { true }, mix = { mix }, factory = null, scope = CoroutineScope(Dispatchers.Unconfined))
            .also(player::addListener)
        player.shuffleModeEnabled = true
        var lastInTheMiddle = 0
        // Every start: the last title of the playback order sits anywhere in the list, mostly not at its end.
        repeat(12) { start ->
            player.setMediaItems((0L until 12L).map { Song(it, "Song $it", "Artist", albumId = 1, albumTitle = "Album", durationMs = 1000, discNumber = 1, trackNumber = 1, isFavorite = false).toMediaItem() }, start, 0)
            idle()
            repeat(11) { player.seekToNextMediaItem() }
            idle()
            val last = player.currentMediaItem?.mediaId
            if (player.currentMediaItemIndex != 11) lastInTheMiddle++

            val order = playOrder()

            assertEquals(16, player.mediaItemCount)
            assertEquals(last, order.first())
            assertEquals((100L..103L).map(MediaIds::song).toSet(), order.drop(1).toSet())
            assertEquals(5, order.size)
        }
        // The usual case was covered: the last title of the playback order was not the last of the list, the mix went in shuffled.
        assertTrue("last title in the middle $lastInTheMiddle times", lastInTheMiddle > 0)
    }

    @Test
    fun `the room of the queue counts what is still to play in playback order`() {
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 12), 9, 0)
        idle()
        repeat(5) { player.seekToNextMediaItem() }
        val order = playOrder()

        // In list order the current title could sit anywhere; 5 of 12 are played (review7 O3).
        assertEquals(7, player.upcomingMusic())
        assertEquals(order.takeLast(2).toSet(), player.lastUpcoming(2).map { player.getMediaItemAt(it).mediaId }.toSet())
        assertEquals(player.lastUpcoming(2).sortedDescending(), player.lastUpcoming(2))

        player.repeatMode = Player.REPEAT_MODE_ALL
        assertEquals(12, player.upcomingMusic())
    }

    @Test
    fun `smart shuffle orders a new queue as soon as it is set`() {
        smart = backwards
        player.shuffleModeEnabled = true

        player.setMediaItems(songs(0 until 6), 2, 0)

        // Right away, before the looper runs: nothing after the start title could load in the random order first.
        assertEquals(listOf("song2", "song5", "song4", "song3", "song1", "song0"), playOrder())
    }

    @Test
    fun `smart shuffle also applies when shuffle comes on before or after the new queue`() {
        smart = backwards
        // As setQueue does it: shuffle first, then the titles.
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 4), 1, 0)
        assertEquals(listOf("song1", "song3", "song2", "song0"), playOrder())

        player.shuffleModeEnabled = false
        player.setMediaItems(songs(10 until 14), 0, 0)
        player.seekTo(2, 0)
        player.shuffleModeEnabled = true
        idle()

        assertEquals(listOf("song12", "song13", "song11", "song10"), playOrder())
    }

    @Test
    fun `changes to the queue don't order it again, play next still follows the current title`() {
        smart = backwards
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 6), 0, 0)
        idle()
        asked.clear()
        player.seekToNextMediaItem()

        player.addMediaItems(player.currentMediaItemIndex + 1, songs(100..100))
        player.addMediaItems(songs(200..200))
        player.removeMediaItem(0)
        idle()

        assertEquals(emptyList<Int>(), asked)
        assertEquals(listOf("song5", "song100", "song4", "song3", "song2", "song1", "song200"), playOrder())
    }

    @Test
    fun `without smart shuffle a new queue keeps its random order with the start title first`() {
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 12), 5, 0)

        val order = playOrder()

        assertEquals(1, asked.size)
        assertEquals("song5", order.first())
        assertEquals(12, order.toSet().size)
    }

    @Test
    fun `once the history is there a queue ordered without it is ordered again, unless it went on`() {
        ready = false
        smart = backwards
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 4), 0, 0)
        idle()
        ready = true
        smart = { items, start -> (listOf(start) + (items.indices - start)).toIntArray() }

        arranger.onReady()
        assertEquals(listOf("song0", "song1", "song2", "song3"), playOrder())

        // A second time, or after skipping, nothing changes.
        ready = false
        smart = backwards
        player.setMediaItems(songs(10 until 14), 0, 0)
        player.seekToNextMediaItem()
        idle()
        ready = true
        smart = { items, start -> (listOf(start) + (items.indices - start)).toIntArray() }
        arranger.onReady()

        assertEquals(listOf("song13", "song12", "song11"), playOrder())
    }

    @Test
    fun `a queue set before the setting is loaded gets the smart order once it is`() {
        // A cold start restores the shuffled queue while smart shuffle can't answer yet (its setting is still loading).
        ready = false
        smart = null
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 5), 0, 0)
        idle()
        ready = true
        smart = backwards

        arranger.onReady()

        assertEquals(listOf("song0", "song4", "song3", "song2", "song1"), playOrder())
    }

    @Test
    fun `a restored queue keeps the order it was saved with, the played titles stay behind`() {
        // Before the restart: 2 and 4 played, 0 plays now, 3 and 1 are still to come.
        restored = intArrayOf(2, 4, 0, 3, 1)
        ready = false
        smart = backwards
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 5), 0, 0)
        idle()

        assertEquals(listOf("song0", "song3", "song1"), playOrder())
        // "Previous" goes back through what played.
        assertEquals("song4", player.getMediaItemAt(player.previousMediaItemIndex).mediaId)
        // The history arriving later doesn't shuffle it again.
        ready = true
        arranger.onReady()
        assertEquals(listOf("song0", "song3", "song1"), playOrder())

        // The next new queue is shuffled as usual.
        player.setMediaItems(songs(0 until 5), 0, 0)
        idle()
        assertEquals(listOf("song0", "song4", "song3", "song2", "song1"), playOrder())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an order that is not a permutation is refused`() {
        ForwardShuffleOrder({ C.INDEX_UNSET }).withOrder(intArrayOf(0, 2, 2))
    }

    @Test
    fun `removing and moving keep the shuffled order of the others`() {
        val order = ForwardShuffleOrder({ C.INDEX_UNSET }, Random(1)).cloneAndSet(6, 2) as ForwardShuffleOrder
        val ids = order.order.map { "abcdef"[it] }

        val removed = order.cloneAndRemove(0, 1) as ForwardShuffleOrder
        assertEquals(ids - 'a', removed.order.map { "bcdef"[it] })

        // "e" moves to the front: a e b c d f
        val moved = order.cloneAndMove(4, 5, 1) as ForwardShuffleOrder
        assertEquals(ids, moved.order.map { "aebcdf"[it] })
    }

    @Test
    fun `a title moves to the place of another in the order, the ones between shift`() {
        val order = intArrayOf(4, 1, 3, 0, 2)

        // Down: 1 takes the place of 0, 3 and 0 move up.
        assertEquals(listOf(4, 3, 0, 1, 2), movedInOrder(order, index = 1, target = 0)!!.toList())
        // Up: 2 takes the place of 1, the others from there move down.
        assertEquals(listOf(4, 2, 1, 3, 0), movedInOrder(order, index = 2, target = 1)!!.toList())
        // One step, as a drag swaps neighbours.
        assertEquals(listOf(4, 3, 1, 0, 2), movedInOrder(order, index = 1, target = 3)!!.toList())
        assertEquals(order.toList(), movedInOrder(order, index = 3, target = 3)!!.toList())
        assertEquals(null, movedInOrder(order, index = 7, target = 3))
    }

    @Test
    fun `moving in the playback order keeps the list and plays the moved title at its new place`() {
        smart = backwards
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 6), 2, 0)
        idle()
        // Smart order: song2, then song5 song4 song3 song1 song0.
        assertEquals(listOf("song2", "song5", "song4", "song3", "song1", "song0"), playOrder())

        // The queue drags song0 up to the place of song5, the title right after the current one.
        assertTrue(arranger.moveInPlayOrder(index = 0, target = 5))
        idle()

        assertEquals(listOf("song2", "song0", "song5", "song4", "song3", "song1"), playOrder())
        // The list itself stays, and the current title with it.
        assertEquals((0 until 6).map { "song$it" }, (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
        assertEquals(2, player.currentMediaItemIndex)
        player.seekToNextMediaItem()
        assertEquals("song0", player.currentMediaItem?.mediaId)
    }

    @Test
    fun `behind the phone's session player a moved order arrives as a source update and is still saved`() {
        smart = backwards
        // On the phone the session player is Media3's CastPlayer around the ExoPlayer, a ForwardingSimpleBasePlayer.
        val sessionPlayer = ForwardingSimpleBasePlayer(player)
        val trigger = QueueSaveTrigger()
        val saves = mutableListOf<Int>()
        sessionPlayer.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (trigger.shouldSave(timeline, reason, sessionPlayer.shuffleModeEnabled)) saves += reason
            }
        })
        // A SimpleBasePlayer takes its first state when it is first read (in the app the media session does so at once).
        sessionPlayer.currentTimeline
        player.shuffleModeEnabled = true
        player.setMediaItems(songs(0 until 6), 2, 0)
        idle()
        assertEquals(listOf(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED), saves)

        assertTrue(arranger.moveInPlayOrder(index = 0, target = 5))
        idle()

        assertEquals(listOf(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE), saves)
        // A source update that leaves the order as it is (a duration became known) saves nothing, nor does one without shuffle.
        assertEquals(false, trigger.shouldSave(sessionPlayer.currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, shuffle = true))
        assertEquals(false, trigger.shouldSave(sessionPlayer.currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE, shuffle = false))
    }

    @Test
    fun `without shuffle or with an unknown title the order is not moved`() {
        player.setMediaItems(songs(0 until 4), 0, 0)
        idle()
        assertEquals(false, arranger.moveInPlayOrder(index = 3, target = 1))

        player.shuffleModeEnabled = true
        idle()
        val before = playOrder()
        assertEquals(false, arranger.moveInPlayOrder(index = 9, target = 1))
        idle()
        assertEquals(before, playOrder())
    }
}
