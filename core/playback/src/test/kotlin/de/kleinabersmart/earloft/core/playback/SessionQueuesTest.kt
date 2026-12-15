package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlayReporter
import de.kleinabersmart.earloft.core.data.repository.PlaybackStateRepository
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * New queues and the saved music queue while casting ([SessionQueues]): what comes back after the process ended without a rejoin.
 * Real [QueuePersistence] on an in-memory database; the player only reports a queue and whether it casts.
 */
@RunWith(RobolectricTestRunner::class)
class SessionQueuesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var persistence: QueuePersistence
    private val factory = FakeFactory()
    private val job = Job()
    private lateinit var queues: SessionQueues
    private var albumId = 0L

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        val dataStore = PreferenceDataStoreFactory.create { File(folder.root, "playback_state.preferences_pb") }
        persistence = QueuePersistence(dataStore, PlaybackStateRepository(db.playbackDao(), NoReporter), LibraryRepository(db.libraryDao()), BookKeys(context, db.bookDao()))
        queues = SessionQueues(persistence, factory, CoroutineScope(Dispatchers.IO + job))
        db.sourceDao().upsert(SourceEntity(sourceId = SOURCE, type = SourceType.LOCAL, name = "Device"))
        albumId = db.mergeDao().insertAlbum(
            AlbumEntity(title = "Album", sortTitle = "Album", normTitle = "album", albumArtistDisplay = "Artist", normAlbumArtist = "artist"),
        )
    }

    @After
    fun tearDown() {
        job.cancel()
        db.close()
    }

    private object NoReporter : PlayReporter {
        override suspend fun report(songId: Long, playedAt: Long, listenedMs: Long, live: Boolean) = Unit
    }

    private suspend fun songs(count: Int): List<Long> = (1..count).map { i ->
        val songId = db.mergeDao().insertSong(
            SongEntity(albumId = albumId, title = "Song $i", normTitle = "song $i", artistDisplay = "Artist", trackNumber = i, durationMs = 1_000, dateAdded = 0),
        )
        db.mergeDao().insertSongSource(SongSourceEntity(uid = "$SOURCE:$songId", songId = songId, sourceId = SOURCE, remoteId = "$songId", seenInGeneration = 1))
        songId
    }

    private fun song(id: Long) = MediaItem.Builder().setMediaId(MediaIds.song(id)).build()

    private fun bookFile(index: Int) = MediaItem.Builder().setMediaId("book:1/$index").build()

    /** Waits for every save launched so far, the delayed ones too. */
    private suspend fun settled() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        job.complete()
        job.join()
    }

    private suspend fun savedSongIds(): List<Long>? = persistence.restore()?.items?.map { it.songId!! }

    @Test
    fun `a music queue started while casting is saved in list order with its start, also when it is shuffled`() = runBlocking {
        val ids = songs(5)
        val player = QueuePlayer(casting = true)

        val handed = queues.windowed(player, ids.map(::song), startIndex = 2, startPositionMs = 3_000, shuffle = true)
        settled()

        val restored = persistence.restore()!!
        assertEquals(ids, restored.items.map { it.songId })
        assertEquals(2, restored.startIndex)
        assertEquals(3_000L, restored.startPositionMs)
        // The receiver knows no shuffle: it gets the queue shuffled already, starting with the start title (review5 C3, P14).
        assertEquals(ids[2], handed.mediaItems.first().songId)
        assertEquals(ids.toSet(), handed.mediaItems.map { it.songId }.toSet())
        // Back on the phone it comes in list order with shuffle on, also after a restart (C3).
        assertEquals(true, restored.shuffle)
        assertEquals(ids.map(::song) to true, factory.started)
    }

    @Test
    fun `a music queue started without shuffle while casting turns the saved shuffle off`() = runBlocking {
        val ids = songs(5)
        queues.windowed(QueuePlayer(casting = true), ids.map(::song), startIndex = 0, startPositionMs = 0, shuffle = true)

        val handed = queues.windowed(QueuePlayer(casting = true), ids.map(::song), startIndex = 1, startPositionMs = 0, shuffle = false)
        settled()

        assertEquals(false, persistence.restore()!!.shuffle)
        assertEquals(ids.map(::song) to false, factory.started)
        assertEquals(ids, handed.mediaItems.map { it.songId })
    }

    @Test
    fun `a queue started without a start position is saved at the start of the title`() = runBlocking {
        val ids = songs(3)

        queues.windowed(QueuePlayer(casting = true), ids.map(::song), startIndex = 7, startPositionMs = C.TIME_UNSET, shuffle = false)
        settled()

        val restored = persistence.restore()!!
        assertEquals(2, restored.startIndex)
        assertEquals(0L, restored.startPositionMs)
    }

    @Test
    fun `a queue started on the phone or a book started while casting is not saved here`() = runBlocking {
        val ids = songs(3)

        queues.windowed(QueuePlayer(casting = false), ids.map(::song), startIndex = 0, startPositionMs = 0, shuffle = false)
        queues.windowed(QueuePlayer(casting = true), listOf(bookFile(0), bookFile(1)), startIndex = 0, startPositionMs = 0, shuffle = false)
        settled()

        assertNull(savedSongIds())
        // A book keeps the music's shuffle for when it comes back.
        assertNull(factory.started)
    }

    @Test
    fun `titles added, moved or removed while casting are saved as the phone gets them back`() = runBlocking {
        val ids = songs(4)
        val player = QueuePlayer(casting = true, items = ids.take(2).map(::song), positionMs = 4_000)
        queues.attach(player)

        // The receiver's window changes; the factory knows the whole queue with the held-back titles.
        factory.remote = ids.map(::song) to 1
        player.replace(ids.take(3).map(::song))
        settled()

        val restored = persistence.restore()!!
        assertEquals(ids, restored.items.map { it.songId })
        assertEquals(1, restored.startIndex)
        assertEquals(4_000L, restored.startPositionMs)
    }

    @Test
    fun `a title that starts while a change waits to be saved is the one saved`() = runBlocking {
        val ids = songs(4)
        val player = QueuePlayer(casting = true, items = ids.take(2).map(::song), positionMs = 59_000)
        queues.attach(player)

        // A title is added in the last second of the current one ...
        factory.remote = ids.map(::song) to 1
        player.replace(ids.take(3).map(::song))
        // ... and the next one starts before the change is saved.
        factory.remote = ids.map(::song) to 2
        player.seek(0)
        settled()

        val restored = persistence.restore()!!
        assertEquals(ids, restored.items.map { it.songId })
        assertEquals(2, restored.startIndex)
        assertEquals(0L, restored.startPositionMs)
    }

    @Test
    fun `titles that only change among the held-back ones are saved too`() = runBlocking {
        val ids = songs(3)
        val player = QueuePlayer(casting = true, items = ids.take(1).map(::song))
        queues.attach(player)

        factory.remote = ids.reversed().map(::song) to 2
        factory.heldBack!!.invoke()
        settled()

        assertEquals(ids.reversed(), savedSongIds())
        assertEquals(2, persistence.restore()!!.startIndex)
    }

    @Test
    fun `nothing is saved while a book is cast, on the phone, or from an empty receiver`() = runBlocking {
        val ids = songs(2)
        factory.remote = ids.map(::song) to 0

        val book = QueuePlayer(casting = true, items = listOf(bookFile(0)))
        queues.attach(book)
        book.replace(listOf(bookFile(0), bookFile(1)))

        val phone = QueuePlayer(casting = false, items = ids.take(1).map(::song))
        queues.attach(phone)
        phone.replace(ids.map(::song))

        factory.remote = emptyList<MediaItem>() to 0
        val empty = QueuePlayer(casting = true, items = ids.take(1).map(::song))
        queues.attach(empty)
        empty.replace(ids.map(::song))
        settled()

        assertNull(savedSongIds())
    }

    @Test
    fun `a new music queue from a long list holds 450 titles from its start, leaving room for more`() {
        val items = (1L..2_000L).map(::song)

        val handed = queues.windowed(QueuePlayer(casting = false), items, startIndex = 300, startPositionMs = 0, shuffle = false)

        assertEquals(MAX_MUSIC_QUEUE - MUSIC_QUEUE_RESERVE, handed.mediaItems.size)
        assertEquals(301L, handed.mediaItems[handed.startIndex].songId)
        assertEquals((301L..750L).toList(), handed.mediaItems.map { it.songId })
    }

    @Test
    fun `a book with more files than the limit stays whole`() {
        val files = (0 until 600).map(::bookFile)

        val handed = queues.windowed(QueuePlayer(casting = false), files, startIndex = 550, startPositionMs = 0, shuffle = false)

        assertEquals(600, handed.mediaItems.size)
        assertEquals(550, handed.startIndex)
    }

    @Test
    fun `a queue that grows beyond the limit drops its oldest played titles`() {
        val player = LocalPlayer((1L..500L).map(::song), current = 30)
        queues.attach(player)

        player.addMediaItems((501L..520L).map(::song))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(MAX_MUSIC_QUEUE, player.mediaItemCount)
        assertEquals(21L, player.getMediaItemAt(0).songId)
        assertEquals(31L, player.currentMediaItem?.songId)
        assertEquals(520L, player.getMediaItemAt(player.mediaItemCount - 1).songId)
    }

    @Test
    fun `with repeat all no title counts as played and none leaves`() {
        val player = LocalPlayer((1L..500L).map(::song), current = 300, repeat = Player.REPEAT_MODE_ALL)
        queues.attach(player)

        player.addMediaItems((501L..512L).map(::song))
        shadowOf(Looper.getMainLooper()).idle()

        // The titles before the current one play again in the next round (review7 O4).
        assertEquals(512, player.mediaItemCount)
        assertEquals(1L, player.getMediaItemAt(0).songId)
        assertEquals(512, player.upcomingMusic())
        assertEquals(0, roomForAdded(player.upcomingMusic(), 3))
    }

    @Test
    fun `without played titles a grown queue stays as it is`() {
        val player = LocalPlayer((1L..500L).map(::song), current = 0)
        queues.attach(player)

        player.addMediaItems((501L..510L).map(::song))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(510, player.mediaItemCount)
        assertEquals(1L, player.currentMediaItem?.songId)
    }

    /** A local player whose queue can grow and shrink, with a current title. */
    private class LocalPlayer(
        private var items: List<MediaItem>,
        private var current: Int,
        private val repeat: Int = Player.REPEAT_MODE_OFF,
    ) : SimpleBasePlayer(Looper.getMainLooper()) {
        init {
            mediaItemCount
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).build() })
            .setRepeatMode(repeat)
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else current)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY)
            .build()

        override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
            items = items.take(index) + mediaItems + items.drop(index)
            if (index <= current) current += mediaItems.size
            return Futures.immediateVoidFuture()
        }

        override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
            items = items.take(fromIndex) + items.drop(toIndex)
            if (toIndex <= current) current -= toIndex - fromIndex
            return Futures.immediateVoidFuture()
        }
    }

    /** Only what the queues ask the cast part for: the whole remote queue and the listener for held-back titles. */
    private class FakeFactory : SessionPlayerFactory {
        var remote: Pair<List<MediaItem>, Int>? = null
        var heldBack: (() -> Unit)? = null

        override fun create(context: Context, localPlayer: ExoPlayer): Player = error("not used")

        override fun maxQueueSize(player: Player): Int =
            if (player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) 50 else Int.MAX_VALUE

        override fun remoteQueue(): Pair<List<MediaItem>, Int>? = remote

        /** What [onRemoteMusicQueue] got last: the list order and the shuffle. */
        var started: Pair<List<MediaItem>, Boolean>? = null

        override fun onRemoteMusicQueue(listOrder: List<MediaItem>, shuffle: Boolean) {
            started = listOrder to shuffle
        }

        override fun setHeldBackListener(listener: (() -> Unit)?) {
            heldBack = listener
        }
    }

    /** A queue the test replaces; [casting] like Media3's cast player. */
    private class QueuePlayer(
        casting: Boolean,
        private var items: List<MediaItem> = emptyList(),
        private var positionMs: Long = 0,
    ) : SimpleBasePlayer(Looper.getMainLooper()) {
        private val deviceInfo = DeviceInfo.Builder(if (casting) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL).build()

        init {
            // SimpleBasePlayer reads its first state on first access without events.
            mediaItemCount
        }

        fun replace(items: List<MediaItem>) {
            this.items = items
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun seek(positionMs: Long) {
            this.positionMs = positionMs
            invalidateState()
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setDeviceInfo(deviceInfo)
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).build() })
            .setCurrentMediaItemIndex(if (items.isEmpty()) C.INDEX_UNSET else 0)
            .setContentPositionMs(positionMs)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_READY)
            .build()
    }

    private companion object {
        const val SOURCE = "local"
    }
}
