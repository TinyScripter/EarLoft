package de.kleinabersmart.earloft.core.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.PlaylistRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.PlaylistEntryEntity
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaylistSyncTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var syncer: LibrarySyncer
    private lateinit var playlists: PlaylistRepository
    private val notices = SyncNotices()
    private val nd = FakeServer("nd", listOf(track("a", "A", 1), track("b", "B", 2), track("c", "C", 3)))

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncer = db.librarySyncer(notices = notices)
        playlists = PlaylistRepository(db, db.playlistDao(), db.syncDao(), NoScheduler)
        syncer.syncAdding(db, nd)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `server playlists are imported in order with duplicates`() = runTest {
        nd.putPlaylist("Mix", listOf("b", "a", "b", "unknown"))

        syncer.syncAdding(db, nd)

        val playlist = playlists.playlists().first().single()
        assertEquals("Mix", playlist.name)
        assertEquals("nd", playlist.serverName)
        assertEquals(3, playlist.songCount)
        assertEquals(listOf("B", "A", "B"), titles(playlist.id))
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `playlists that cannot be read do not fail the sync of the songs`() = runTest {
        nd.playlistFailure = IOException("no access to playlists")
        nd.tracks = nd.tracks + track("d", "D", 4)

        assertTrue(syncer.syncSafely(nd))

        assertTrue("nd" !in syncer.failures.value)
        assertEquals(4, db.mergeDao().countSongSources("nd"))
        nd.playlistFailure = null
    }

    @Test
    fun `a server removed while its playlists sync leaves none behind`() = runTest {
        nd.putPlaylist("Mix", listOf("a"))
        // Removing the server doesn't wait for its sync: by the time the playlists are written, it is gone.
        db.sourceDao().delete("nd")

        PlaylistSyncer(db, db.playlistDao(), db.syncDao(), notices).sync("nd", nd)

        assertTrue(db.playlistDao().getBoundTo("nd").isEmpty())
    }

    @Test
    fun `a playlist adopted while songs were missing is completed later and never sent shortened`() = runTest {
        nd.putPlaylist("Mix", listOf("a", "d"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        assertEquals(listOf("A"), titles(id))
        assertEquals("the page says one song is unknown", 1, playlists.playlists().first().single().unknownSongs)

        // A change in the app would send [a, b] and remove "d" on the server: the server version wins instead.
        playlists.addSongs(id, listOf(songId("b")))
        assertTrue(processor().process())
        assertTrue(nd.calls.none { it.startsWith("replace") })

        // The next full sync brings "d" and adopts the playlist again, now complete.
        nd.tracks = nd.tracks + track("d", "D", 4)
        syncer.syncAdding(db, nd)
        assertEquals(listOf("A", "D"), titles(id))
        assertEquals(0, playlists.playlists().first().single().unknownSongs)
    }

    @Test
    fun `local change is sent when the server playlist is unchanged`() = runTest {
        nd.putPlaylist("Mix", listOf("a"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id

        playlists.addSongs(id, listOf(songId("b")))
        playlists.rename(id, "Mix 2")
        syncer.syncAdding(db, nd)
        assertEquals(listOf("A", "B"), titles(id))

        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix 2 [a, b]"), nd.calls)

        // Our own sent state doesn't count as a server change on the next sync.
        syncer.syncAdding(db, nd)
        assertEquals("Mix 2", playlists.playlists().first().single().name)
        assertEquals(listOf("A", "B"), titles(id))
    }

    @Test
    fun `new order is sent as a whole and kept after the next sync`() = runTest {
        nd.putPlaylist("Mix", listOf("a", "b", "c", "a"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        val entries = playlists.playlist(id).first()!!.entries

        // The second "A" to the front, "C" to the end.
        playlists.reorder(id, listOf(entries[3], entries[1], entries[0], entries[2]).map { it.entryId })
        assertEquals(listOf("A", "B", "A", "C"), titles(id))
        assertEquals(listOf(entries[3].entryId, entries[1].entryId), playlists.playlist(id).first()!!.entries.take(2).map { it.entryId })

        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix [a, b, a, c]"), nd.calls)
        syncer.syncAdding(db, nd)
        assertEquals(listOf("A", "B", "A", "C"), titles(id))
    }

    @Test
    fun `entries a sync brought while sorting follow the new order instead of jumping to the front`() = runTest {
        nd.putPlaylist("Mix", listOf("a", "b"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        val (a, b) = playlists.playlist(id).first()!!.entries.map { it.entryId }
        // While sorting: a third song comes in (the screen only knows A and B).
        db.playlistDao().insertEntries(listOf(PlaylistEntryEntity(playlistId = id, songId = songId("c"), position = db.playlistDao().nextPosition(id))))

        playlists.reorder(id, listOf(b, a))

        // review5 P60: C stayed at its small position and came first.
        assertEquals(listOf("B", "A", "C"), titles(id))
    }

    @Test
    fun `server change wins over an unsent local change`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        playlists.addSongs(id, listOf(songId("b")))

        nd.putPlaylist("From the neighbor", listOf("c"), remoteId)
        syncer.syncAdding(db, nd)

        assertEquals("From the neighbor", playlists.playlists().first().single().name)
        assertEquals(listOf("C"), titles(id))
        assertEquals(0, db.syncDao().countActions())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `server change over an unsent local change is announced`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        val received = mutableListOf<SyncNotice>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { notices.notices.toList(received) }

        // Without a pending change there is nothing to report.
        nd.putPlaylist("From the neighbor", listOf("b"), remoteId)
        syncer.syncAdding(db, nd)
        assertTrue(received.isEmpty())

        playlists.addSongs(id, listOf(songId("c")))
        nd.putPlaylist("Once more", listOf("a"), remoteId)
        syncer.syncAdding(db, nd)

        assertEquals(listOf<SyncNotice>(SyncNotice.PlaylistReplacedByServer("Once more")), received)
        job.cancel()
    }

    @Test
    fun `server change noticed while sending wins as well`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        playlists.addSongs(id, listOf(songId("b")))
        nd.putPlaylist("Mix", listOf("c", "a"), remoteId)

        assertTrue(processor().process())

        assertTrue(nd.calls.isEmpty())
        assertEquals(listOf("C", "A"), titles(id))
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `a change whose sending broke off wins over the half written server playlist`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a", "b"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        playlists.addSongs(id, listOf(songId("c")))
        // Emby: the first attempt already removed entries and then aborted.
        db.syncDao().getActions().forEach { db.syncDao().incrementAttempts(it.actionId) }
        nd.putPlaylist("Mix", listOf("a"), remoteId)

        syncer.syncAdding(db, nd)
        assertEquals(listOf("A", "B", "C"), titles(id))

        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix [a, b, c]"), nd.calls)
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `a second change before the next try keeps the broken-off sending ahead of the half written server playlist`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a", "b"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        playlists.addSongs(id, listOf(songId("c")))
        db.syncDao().getActions().forEach { db.syncDao().incrementAttempts(it.actionId) }
        nd.putPlaylist("Mix", listOf("a"), remoteId)
        // Changed again before the next try: the action is created anew, but it is still not a first attempt.
        playlists.addSongs(id, listOf(songId("a")))

        syncer.syncAdding(db, nd)
        assertEquals(listOf("A", "B", "C", "A"), titles(id))

        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix [a, b, c, a]"), nd.calls)
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `a change during a sending that then breaks off keeps the local playlist ahead of the half written server one`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a", "b"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        playlists.addSongs(id, listOf(songId("c")))
        // While the first try is under way, the playlist changes in the app; then the try breaks off half written (Emby).
        nd.whileReplacing = {
            nd.whileReplacing = null
            playlists.addSongs(id, listOf(songId("a")))
            nd.putPlaylist("Mix", listOf("a"), remoteId)
            nd.failure = java.io.IOException("connection lost")
        }
        assertFalse(processor().process())
        nd.failure = null

        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix [a, b, c, a]"), nd.calls)
        assertEquals(listOf("A", "B", "C", "A"), titles(id))
    }

    @Test
    fun `a playlist the server suddenly lists empty or cut down waits for a full sync`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a", "b", "c"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id

        // The music library is hidden from the account: the playlist is still listed, but without its songs.
        for (rest in listOf(emptyList(), listOf("a"))) {
            nd.putPlaylist("Mix", rest, remoteId)
            assertTrue(syncer.quickSync(nd))
            assertEquals(listOf("A", "B", "C"), titles(id))
        }

        // Back again: other changes arrive with the intermediate sync as before.
        nd.putPlaylist("Mix", listOf("c", "a"), remoteId)
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("C", "A"), titles(id))

        // Really emptied on the server: the full sync, which found the library, adopts it.
        nd.putPlaylist("Mix", emptyList(), remoteId)
        assertTrue(syncer.quickSync(nd))
        assertEquals(listOf("C", "A"), titles(id))
        syncer.syncAdding(db, nd)
        assertEquals(emptyList<String>(), titles(id))
    }

    @Test
    fun `a change here to a playlist the server suddenly lists empty waits until its songs are back`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a", "b"))
        syncer.syncAdding(db, nd)
        val id = playlists.playlists().first().single().id
        val before = db.playlistDao().getPlaylist(id)!!.remoteUpdatedAt!!
        playlists.addSongs(id, listOf(songId("c")))

        // The music library is hidden from the account: neither adopted here nor filled up there.
        nd.putPlaylist("Mix", emptyList(), remoteId)
        assertTrue(processor().process())
        assertEquals(listOf("A", "B", "C"), titles(id))
        assertTrue(nd.calls.isEmpty())
        assertEquals("still a first attempt", 0, db.syncDao().getActions().single().attempts)

        // Back again as it was (Emby's state is a hash of the songs): now the change goes out.
        nd.putPlaylist("Mix", listOf("a", "b"), remoteId, changedAt = before)
        syncer.syncAdding(db, nd)
        assertTrue(processor().process())
        assertEquals(listOf("replace pl1 Mix [a, b, c]"), nd.calls)
        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `playlist deleted on the server disappears`() = runTest {
        val remoteId = nd.putPlaylist("Mix", listOf("a"))
        syncer.syncAdding(db, nd)

        nd.playlists.remove(remoteId)
        syncer.syncAdding(db, nd)

        assertTrue(playlists.playlists().first().isEmpty())
    }

    @Test
    fun `playlist created in the app is created on the server and deleted there`() = runTest {
        val id = playlists.create("New", "nd", listOf(songId("a"), songId("c")))
        assertTrue(processor().process())
        assertEquals(listOf("create New [a, c]"), nd.calls)

        // The next sync recognizes it again and doesn't create it twice.
        syncer.syncAdding(db, nd)
        assertEquals(listOf(id), playlists.playlists().first().map { it.id })

        playlists.delete(id)
        assertTrue(processor().process())
        assertEquals("delete pl1", nd.calls.last())
        assertTrue(nd.playlists.isEmpty())
    }

    @Test
    fun `playlist deleted before it was sent is never sent`() = runTest {
        val id = playlists.create("New", "nd", listOf(songId("a")))
        playlists.delete(id)

        assertEquals(0, db.syncDao().countActions())
    }

    @Test
    fun `local playlist stays on the device`() = runTest {
        val id = playlists.create("Only here", null, listOf(songId("a")))
        playlists.addSongs(id, listOf(songId("b")))
        playlists.rename(id, "Only here!")

        assertEquals(0, db.syncDao().countActions())
        assertEquals(null, playlists.playlists().first().single().serverName)
    }

    @Test
    fun `songs missing on the server are marked and left out when sending`() = runTest {
        syncer.syncAdding(db, FakeLocalSource(listOf(track("1", "Local only", 9))))
        val localSongId = db.syncDao().getSongSource("local:1")!!.songId

        val id = playlists.create("New", "nd", listOf(songId("a"), localSongId))

        assertEquals(listOf(false, true), playlists.playlist(id).first()!!.entries.map { it.missingOnServer })
        assertTrue(processor().process())
        assertEquals(listOf("create New [a]"), nd.calls)
    }

    private fun processor() = db.syncQueueProcessor(nd, notices = notices)

    private suspend fun songId(remoteId: String) = db.syncDao().getSongSource("nd:$remoteId")!!.songId

    private suspend fun titles(playlistId: Long) = playlists.playlist(playlistId).first()!!.entries.map { it.song.title }

    private fun track(remoteId: String, title: String, trackNumber: Int) = RawTrack(
        remoteId = remoteId,
        title = title,
        artistDisplay = "Band",
        artists = listOf(RawArtist("Band")),
        albumTitle = "Album",
        albumArtistDisplay = "Band",
        albumArtists = listOf(RawArtist("Band")),
        trackNumber = trackNumber,
        durationMs = 100_000,
        lastModified = 1,
    )
}
