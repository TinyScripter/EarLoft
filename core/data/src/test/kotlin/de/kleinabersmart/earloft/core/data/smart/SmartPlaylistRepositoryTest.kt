package de.kleinabersmart.earloft.core.data.smart

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.SyncActivity
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.SmartPlaylistEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.database.model.SmartPlaylistCandidateRow
import de.kleinabersmart.earloft.core.model.SmartPlaylistContents
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.Song
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmartPlaylistRepositoryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: EarLoftDatabase
    private lateinit var availability: FakeAvailability
    private val syncActivity = SyncActivity()
    private lateinit var repository: SmartPlaylistRepository
    private var albumId = 0L
    private val songIds = HashMap<String, Long>()

    /** Reachable servers as the test sets them; `null` = everything. */
    private inner class FakeAvailability : SmartPlaylistAvailability(context, LibrarySettings(context), db.sourceDao(), ServerReachability()) {
        val sources = MutableStateFlow<Set<String>?>(null)
        override fun reachableSources(): Flow<Set<String>?> = sources
        override suspend fun current(): Set<String>? = sources.value
    }

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java).allowMainThreadQueries().build()
        availability = FakeAvailability()
        repository = SmartPlaylistRepository(db, db.smartPlaylistDao(), db.downloadDao(), availability, syncActivity)
        repository.clock = { NOW }
        db.sourceDao().upsert(SourceEntity(sourceId = LOCAL, type = SourceType.LOCAL, name = "Device"))
        db.sourceDao().upsert(SourceEntity(sourceId = NAV, type = SourceType.SUBSONIC, name = "Navidrome"))
        albumId = db.mergeDao().insertAlbum(
            AlbumEntity(title = "Takk", sortTitle = "Takk", normTitle = "takk", albumArtistDisplay = "Sigur Rós", normAlbumArtist = "sigur ros"),
        )
        add("Glósóli", NAV, favorite = true)
        add("Hoppípolla", LOCAL, favorite = true)
        add("Sæglópur", NAV)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `saving needs a rule or a limit and a name`() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.create("Empty", SmartPlaylistSpec()) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.create("  ", FAVORITES) } }
        val onlyLimit = repository.create("  Hundert  ", SmartPlaylistSpec(sort = SmartPlaylistSort.LAST_PLAYED_ASC, limit = 100))
        assertEquals("Hundert", repository.get(onlyLimit)!!.name)

        val id = repository.create("Favorites", FAVORITES)
        assertEquals(FAVORITES, repository.get(id)!!.spec)
        assertTrue(repository.rename(id, "Beste"))
        assertEquals(listOf("Beste", "Hundert"), repository.getAll().map { it.name })
        assertTrue(repository.get(id)!!.backupKey().isNotEmpty())
        repository.delete(id)
        assertFalse(repository.update(id, "Gone", FAVORITES))
    }

    @Test
    fun `the songs follow the library while observed`() = runBlocking {
        val values = Channel<List<Song>>(Channel.UNLIMITED)
        val job = launch(Dispatchers.IO) { repository.songs(FAVORITES, seed = 1).collect { values.send(it) } }
        try {
            assertEquals(listOf("Glósóli", "Hoppípolla"), values.next().titles())
            db.syncDao().setSongFavorite(songIds.getValue("Sæglópur"), true, 2)
            assertEquals(listOf("Glósóli", "Hoppípolla", "Sæglópur"), values.next().titles())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `a playlist using the history follows plays`() = runBlocking {
        val neverPlayed = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(null, 0)))
        val values = Channel<List<Song>>(Channel.UNLIMITED)
        val job = launch(Dispatchers.IO) { repository.songs(neverPlayed, seed = 1).collect { values.send(it) } }
        try {
            assertEquals(3, values.next().size)
            db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = songIds.getValue("Glósóli"), playedAt = NOW, listenedMs = 1))
            assertEquals(listOf("Hoppípolla", "Sæglópur"), values.next().titles())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `only what can play right now, except for downloading`() = runBlocking {
        val values = Channel<List<Song>>(Channel.UNLIMITED)
        val job = launch(Dispatchers.IO) { repository.songs(FAVORITES, seed = 1).collect { values.send(it) } }
        try {
            assertEquals(2, values.next().size)
            // No network, or mobile data without the switch: only what is on the device.
            availability.sources.value = emptySet()
            assertEquals(listOf("Hoppípolla"), values.next().titles())
            availability.sources.value = setOf(NAV)
            assertEquals(2, values.next().size)
        } finally {
            job.cancel()
        }
        availability.sources.value = emptySet()
        val id = repository.create("Favorites", FAVORITES)
        assertEquals(listOf("Hoppípolla"), repository.songsNow(id).titles())
        assertEquals(1, repository.summary(FAVORITES).songCount)
        assertEquals(listOf("Glósóli", "Hoppípolla").map { songIds.getValue(it) }, repository.songIdsToDownload(id))
    }

    @Test
    fun `the download status counts all matches, also those that can't play right now`() = runBlocking {
        val values = Channel<SmartPlaylistContents>(Channel.UNLIMITED)
        val job = launch(Dispatchers.IO) { repository.contents(FAVORITES, seed = 1).collect { values.send(it) } }
        try {
            val all = listOf("Glósóli", "Hoppípolla").map { songIds.getValue(it) }
            values.next().let { assertEquals(2, it.songs.size); assertEquals(all, it.matchingSongIds) }
            availability.sources.value = emptySet()
            values.next().let { assertEquals(listOf("Hoppípolla"), it.songs.titles()); assertEquals(all, it.matchingSongIds) }
        } finally {
            job.cancel()
        }
        // A random order can't be downloaded: no matches needed.
        val random = SmartPlaylistSpec(rules = FAVORITES.rules, sort = SmartPlaylistSort.RANDOM)
        val contents = withTimeout(5_000) { repository.contents(random, seed = 1).first() }
        assertEquals(1, contents.songs.size)
        assertTrue(contents.matchingSongIds.isEmpty())
    }

    @Test
    fun `an artist rule stores the key the sync gives the artist`() {
        assertEquals(repository.artistKey("Sigur Rós"), repository.artistKey("  sigur ros "))
        assertNotEquals(repository.artistKey("Sigur Rós"), repository.artistKey("Sigur"))
    }

    @Test
    fun `a random order is stable for its seed and picks after shuffling`() = runBlocking {
        (1..30).forEach { add("Song $it", NAV) }
        val random = SmartPlaylistSpec(sort = SmartPlaylistSort.RANDOM, limit = 5)
        val id = repository.create("Random", random)

        val first = repository.songsNow(id, seed = 7).titles()
        assertEquals(5, first.size)
        assertEquals(first, repository.songsNow(id, seed = 7).titles())
        assertNotEquals(first, repository.songsNow(id, seed = 8).titles())
        assertEquals(5, repository.summary(random, seed = 7).songCount)
        // Not downloadable: the selection changes every time.
        assertNull(repository.songIdsToDownload(id))
        // Over many seeds every song gets picked: the limit applies after shuffling, not to the first songs by ID.
        val picked = (1L..200L).flatMapTo(HashSet()) { repository.songsNow(id, seed = it).titles() }
        assertEquals(33, picked.size)
    }

    @Test
    fun `a song that starts matching leaves the random order of the others as it was`() {
        val rows = (1L..50L).map { SmartPlaylistCandidateRow(it, 1) }
        val before = shuffled(rows, seed = 3, limit = null).map { it.songId }
        val after = shuffled(rows + SmartPlaylistCandidateRow(51, 1), seed = 3, limit = null).map { it.songId }
        assertEquals(before, after - 51L)
        assertNotEquals((1L..50L).toList(), before)
    }

    @Test
    fun `unreadable rules list nothing instead of the whole library`() = runBlocking {
        val id = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "Broken", specJson = "{oops", updatedAt = 1, backupKey = "k"))
        assertFalse(repository.get(id)!!.spec.isComplete)
        assertTrue(repository.songsNow(id).isEmpty())
    }

    @Test
    fun `the list of playlists counts again after a sync and when the availability changes`() = runBlocking {
        val recounts = Channel<SmartPlaylistRepository.Recount>(Channel.UNLIMITED)
        val collecting = launch(Dispatchers.Unconfined) { repository.recounts().collect { recounts.send(it) } }
        suspend fun next() = withTimeout(5_000) { recounts.receive() }

        val first = next()
        assertNull(first.reachable)
        syncActivity.started()
        syncActivity.started()
        syncActivity.finished()
        assertTrue("not while a sync still runs", recounts.tryReceive().isFailure)
        syncActivity.finished()
        val afterSync = next()
        assertNull(afterSync.reachable)
        assertNotEquals("a new recount with the same availability", first, afterSync)
        availability.sources.value = setOf(LOCAL)
        assertEquals(setOf(LOCAL), next().reachable)
        // The counts follow it: only songs of the device.
        assertEquals(1, repository.summary(FAVORITES, setOf(LOCAL)).songCount)
        assertEquals(2, repository.summary(FAVORITES, null).songCount)
        collecting.cancel()
    }

    @Test
    fun `the list of playlists is counted at once even while a long scan runs`() = runBlocking {
        syncActivity.started()
        val recounts = Channel<SmartPlaylistRepository.Recount>(Channel.UNLIMITED)
        val collecting = launch(Dispatchers.Unconfined) { repository.recounts().collect { recounts.send(it) } }

        assertNull(withTimeout(5_000) { recounts.receive() }.reachable)
        assertTrue("no second one until the scan ends", recounts.tryReceive().isFailure)
        syncActivity.finished()
        withTimeout(5_000) { recounts.receive() }
        collecting.cancel()
    }

    @Test
    fun `renaming keeps rules this version can't read`() = runBlocking {
        val newer = """{"version":9,"match":"ALL","sort":"MOOD","limit":20,"rules":[{"type":"favorite"}],"extra":1}"""
        val fromNewer = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "Newer", specJson = newer, updatedAt = 1, backupKey = "n"))
        val broken = db.smartPlaylistDao().insert(SmartPlaylistEntity(name = "Broken", specJson = "{oops", updatedAt = 1, backupKey = "b"))

        assertTrue(repository.rename(fromNewer, " Renamed "))
        assertTrue(repository.rename(broken, "Fixed name"))

        val renamed = db.smartPlaylistDao().get(fromNewer)!!
        assertEquals("Renamed" to newer, renamed.name to renamed.specJson)
        assertEquals(NOW, renamed.updatedAt)
        assertEquals("Fixed name" to "{oops", db.smartPlaylistDao().get(broken)!!.let { it.name to it.specJson })
        assertFalse(repository.rename(-1, "Gone"))
    }

    @Test
    fun `availability without a network or over mobile data without the switch is the device only`() = runBlocking {
        val servers = setOf("a", "b")
        assertEquals(emptySet<String>(), availableSources(NetworkKind.NONE, true, servers) { servers })
        assertEquals(emptySet<String>(), availableSources(NetworkKind.MOBILE, false, servers) { error("no probe over mobile data") })
        assertNull(availableSources(NetworkKind.MOBILE, true, servers) { servers })
        assertNull(availableSources(NetworkKind.WIFI, false, servers) { servers })
        assertEquals(setOf("a"), availableSources(NetworkKind.WIFI, false, servers) { setOf("a", "gone") })
        assertNull(availableSources(NetworkKind.WIFI, false, emptySet()) { error("nothing to probe") })
    }

    private suspend fun de.kleinabersmart.earloft.core.model.SmartPlaylist.backupKey(): String =
        db.smartPlaylistDao().get(id)!!.backupKey

    private suspend fun <T> Channel<T>.next(): T = withTimeout(5_000) { receive() }

    private fun List<Song>.titles() = map { it.title }

    private suspend fun add(title: String, sourceId: String, favorite: Boolean = false) {
        val songId = db.mergeDao().insertSong(
            SongEntity(
                albumId = albumId, title = title, normTitle = title.lowercase(), artistDisplay = "Sigur Rós",
                trackNumber = songIds.size + 1, durationMs = 1_000, isFavorite = favorite, dateAdded = 0,
            ),
        )
        db.mergeDao().insertSongSource(SongSourceEntity(uid = "$sourceId:$title", songId = songId, sourceId = sourceId, remoteId = title, seenInGeneration = 1))
        songIds[title] = songId
    }

    private companion object {
        const val LOCAL = "local"
        const val NAV = "nav"
        const val NOW = 1_800_000_000_000L
        val FAVORITES = SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true)))
    }
}
