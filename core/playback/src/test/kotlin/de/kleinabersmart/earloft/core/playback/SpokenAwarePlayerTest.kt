package de.kleinabersmart.earloft.core.playback

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class SpokenAwarePlayerTest {

    @Test
    fun `books use the default steps of 10 s back and 30 s forward`() {
        val player = SpokenAwarePlayer(FakePlayer(item("book:1/0", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER), positionMs = 60_000))

        assertEquals(10_000L, player.seekBackIncrement)
        assertEquals(30_000L, player.seekForwardIncrement)
        player.seekBack()
        assertEquals(50_000L, player.currentPosition)
        player.seekForward()
        assertEquals(80_000L, player.currentPosition)
    }

    @Test
    fun `episodes and books follow their own settings`() {
        val episode = SpokenAwarePlayer(FakePlayer(item("book:2/0", MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE), positionMs = 60_000))
        episode.bookSteps = SeekSteps(5, 60)
        episode.podcastSteps = SeekSteps(15, 45)

        assertEquals(SeekSteps(15, 45), episode.currentSteps)
        episode.seekForward()
        assertEquals(105_000L, episode.currentPosition)
    }

    @Test
    fun `changed steps are reported to listeners such as the session`() {
        val player = SpokenAwarePlayer(FakePlayer(item("book:2/0", MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE), positionMs = 0))
        val reported = mutableListOf<String>()
        player.addListener(object : Player.Listener {
            override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
                reported += "back $seekBackIncrementMs"
            }

            override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
                reported += "forward $seekForwardIncrementMs"
            }
        })

        player.bookSteps = SeekSteps(5, 60)
        player.podcastSteps = SeekSteps(10, 45)
        player.podcastSteps = SeekSteps(10, 45)

        assertEquals(listOf("forward 45000"), reported)
    }

    @Test
    fun `beyond the first or last file the player holds the book seeks itself`() {
        // Casting a book with many files: the player holds a window, its first file has no previous one (review5 P13).
        val player = SpokenAwarePlayer(FakePlayer(item("book:1/7", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER), positionMs = 3_000))
        val asked = mutableListOf<Long>()
        player.bookSeek = { delta -> asked += delta; true }

        player.seekBack()
        assertEquals(listOf(-10_000L), asked)
        assertEquals(3_000L, player.currentPosition)

        player.seekTo(FakePlayer.DURATION_MS - 5_000)
        player.seekForward()
        assertEquals(listOf(-10_000L, 30_000L), asked)

        // Within the file the player seeks as before.
        player.seekTo(60_000)
        player.seekBack()
        assertEquals(50_000L, player.currentPosition)
        assertEquals(2, asked.size)

        // The book can't: to the start of the file as before.
        player.bookSeek = { false }
        player.seekTo(3_000)
        player.seekBack()
        assertEquals(0L, player.currentPosition)
    }

    @Test
    fun `music keeps the player's own steps`() {
        val player = SpokenAwarePlayer(FakePlayer(item("song:1", MediaMetadata.MEDIA_TYPE_MUSIC), positionMs = 60_000))

        assertEquals(null, player.currentSteps)
        assertEquals(FakePlayer.MUSIC_INCREMENT_MS, player.seekBackIncrement)
    }

    @Test
    fun `the chapter stands before the author for notification and lock screen`() {
        val player = SpokenAwarePlayer(FakePlayer(item("book:1/0", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER, artist = "Jo Nesbø"), positionMs = 0))
        val reported = mutableListOf<String?>()
        player.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                reported += mediaMetadata.artist?.toString()
            }
        })

        player.showChapter("Chapter 3")
        player.showChapter("Chapter 3")
        assertEquals("Chapter 3 · Jo Nesbø", player.mediaMetadata.artist.toString())
        player.showChapter(null)

        assertEquals("Jo Nesbø", player.mediaMetadata.artist.toString())
        assertEquals(listOf("Chapter 3 · Jo Nesbø", "Jo Nesbø"), reported)
    }

    @Test
    fun `the chapter's image replaces the cover until a chapter without one`() {
        val player = SpokenAwarePlayer(FakePlayer(item("book:1/0", MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, artist = "Show"), positionMs = 0))
        val cover = player.mediaMetadata.artworkUri
        val image = android.net.Uri.parse("content://covers/chapter/1/0a")

        player.showChapter("Topic", image)
        assertEquals(image, player.mediaMetadata.artworkUri)

        player.showChapter("Goodbye")
        assertEquals(cover, player.mediaMetadata.artworkUri)
        assertEquals("Goodbye · Show", player.mediaMetadata.artist.toString())
    }

    @Test
    fun `music keeps its metadata`() {
        val player = SpokenAwarePlayer(FakePlayer(item("song:1", MediaMetadata.MEDIA_TYPE_MUSIC, artist = "Queen"), positionMs = 0))

        player.showChapter("Chapter 3")

        assertEquals("Queen", player.mediaMetadata.artist.toString())
    }

    @Test
    fun `play after the end of a book of several files begins with its first file`() {
        val files = (0..2).map { item("book:1/$it", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER) }
        val fake = EndedQueuePlayer(files)
        val player = SpokenAwarePlayer(fake)

        player.seekToDefaultPosition()

        assertEquals(0, fake.index)
        assertEquals(0L, fake.positionMs)
    }

    @Test
    fun `play after the end of a cast window begins with the book's first file, not the window's`() {
        // While casting a book of many files the player holds a window from the continuation file on (review6 9.3).
        val window = (50..52).map { item("book:1/$it", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER) }
        val fake = EndedQueuePlayer(window)
        val player = SpokenAwarePlayer(fake)
        var asked = 0
        player.bookStart = { asked++; true }

        player.seekToDefaultPosition()

        assertEquals(1, asked)
        assertEquals("the book's own seek loads the first file", 2, fake.index)
    }

    @Test
    fun `play after the end of an episode or a song seeks to the default position of the current item`() {
        val episodes = (0..2).map { item("book:$it/0", MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE) }
        val songs = (0..2).map { item("song:$it", MediaMetadata.MEDIA_TYPE_MUSIC) }

        for (queue in listOf(episodes, songs)) {
            val fake = EndedQueuePlayer(queue)
            SpokenAwarePlayer(fake).seekToDefaultPosition()
            assertEquals(2, fake.index)
        }
    }

    @Test
    fun `the headset button after the end of a book begins with its first file`() {
        // The service hands this player to the media buttons (review6 XN7); Media3's play/pause asks it for the default position.
        val files = (0..2).map { item("book:1/$it", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER) }
        val fake = EndedQueuePlayer(files)

        Util.handlePlayPauseButtonAction(SpokenAwarePlayer(fake))

        assertEquals(0, fake.index)
        assertEquals(0L, fake.positionMs)
    }

    @Test
    fun `the service's headset button after the end of a book begins with its first file`() {
        // The wiring of the service (review6 XN7): its media buttons act on the session player, not on the raw one.
        val files = (0..2).map { item("book:1/$it", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER) }
        val fake = EndedQueuePlayer(files)
        val controls = spokenControls(fake, Handler(Looper.getMainLooper()), doubleTapTimeoutMs = 300, next = {}, previous = {})

        assertTrue(controls.mediaButtons.onMediaButton(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK), external = true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

        assertEquals(0, fake.index)
        assertEquals(0L, fake.positionMs)
    }

    @Test
    fun `a book that has not ended keeps its position when the default position is asked for`() {
        val files = (0..2).map { item("book:1/$it", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER) }
        val fake = EndedQueuePlayer(files, state = Player.STATE_READY)

        SpokenAwarePlayer(fake).seekToDefaultPosition()

        assertEquals(2, fake.index)
    }

    private fun item(mediaId: String, mediaType: Int, artist: String? = null) = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(MediaMetadata.Builder().setMediaType(mediaType).setArtist(artist).build())
        .build()

    /** A queue whose last item is current, by default at its end ([state] ended); seeking sets item and position. */
    private class EndedQueuePlayer(private val items: List<MediaItem>, private val state: Int = Player.STATE_ENDED) :
        SimpleBasePlayer(Looper.getMainLooper()) {
        var index = items.lastIndex
        var positionMs = FakePlayer.DURATION_MS

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).setDurationUs(FakePlayer.DURATION_MS * 1000).build() })
            .setCurrentMediaItemIndex(index)
            .setPlaybackState(state)
            .setContentPositionMs(positionMs)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            index = mediaItemIndex
            this.positionMs = if (positionMs == C.TIME_UNSET) 0L else positionMs
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    /** An item of ten minutes; seeking only sets the position. */
    private class FakePlayer(private val item: MediaItem, private var positionMs: Long) : SimpleBasePlayer(Looper.getMainLooper()) {

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder(item.mediaId).setMediaItem(item).setDurationUs(DURATION_MS * 1000).build()))
            .setPlaybackState(Player.STATE_READY)
            .setContentPositionMs(positionMs)
            .setSeekBackIncrementMs(MUSIC_INCREMENT_MS)
            .setSeekForwardIncrementMs(MUSIC_INCREMENT_MS)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            this.positionMs = positionMs
            return Futures.immediateVoidFuture()
        }

        companion object {
            const val DURATION_MS = 600_000L
            const val MUSIC_INCREMENT_MS = 5_000L
        }
    }
}
