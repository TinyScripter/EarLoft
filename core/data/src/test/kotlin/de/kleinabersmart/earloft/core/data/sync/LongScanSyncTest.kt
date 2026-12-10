package de.kleinabersmart.earloft.core.data.sync

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.repository.FavoritesRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.LongScanNeededException
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RawArtist
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/**
 * A file share whose first scan reads many files (`datasource_webdav_plex.md` 2.3, W1b): handed to the scan worker, skipped by other
 * syncs meanwhile, resumed after an interruption without reading again, and like every share: a renamed file keeps its favorite, an
 * emptied share removes nothing at once.
 */
@RunWith(RobolectricTestRunner::class)
class LongScanSyncTest {

    private lateinit var db: EarLoftDatabase
    private lateinit var syncer: LibrarySyncer
    private val scheduler = RecordingLongScans()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EarLoftDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncer = db.librarySyncer(longScans = scheduler)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a scan that would read many files is handed to the worker, not reported as a failure`() = runTest {
        val share = FakeLongShare("share", tracks(5))
        db.sourceDao().insertIfAbsent(share.entity())

        assertTrue(syncer.syncSafely(share))

        assertEquals(listOf("share"), scheduler.scheduled)
        assertEquals(emptyMap<String, SyncFailure>(), syncer.failures.value)
        assertEquals(0, share.reads)
        assertTrue(db.libraryDao().observeSongRows().first().isEmpty())
    }

    @Test
    fun `while the worker has the share, other syncs leave it alone, the worker's own runs`() = runTest {
        val share = FakeLongShare("share", tracks(5))
        db.sourceDao().insertIfAbsent(share.entity())
        scheduler.pending += "share"

        assertTrue(syncer.syncSafely(share))
        assertEquals(0, share.scans)

        val planned = mutableListOf<Int>()
        assertTrue(withContext(LongScan(onPlanned = { planned += it })) { syncer.syncSafely(share) })
        assertEquals(listOf(5), planned)
        assertEquals(5, db.libraryDao().observeSongRows().first().size)
        assertEquals(emptyList<String>(), scheduler.scheduled)
    }

    @Test
    fun `an interrupted scan keeps what it committed, removes nothing and resumes without reading it again`() = runTest {
        val share = FakeLongShare("share", tracks(6), failAfterBatches = 1)
        db.sourceDao().insertIfAbsent(share.entity())

        assertFalse(withContext(LongScan()) { syncer.syncSafely(share) })
        assertEquals(2, db.libraryDao().observeSongRows().first().size)
        assertEquals(0L, db.sourceDao().get("share")!!.lastFullSyncAt)

        share.failAfterBatches = null
        share.reads = 0
        val planned = mutableListOf<Int>()
        assertTrue(withContext(LongScan(onPlanned = { planned += it })) { syncer.syncSafely(share) })

        assertEquals(listOf(4), planned)
        assertEquals(4, share.reads)
        assertEquals(6, db.libraryDao().observeSongRows().first().size)
        assertTrue(db.sourceDao().get("share")!!.lastFullSyncAt > 0L)
    }

    @Test
    fun `a renamed file on a share keeps its favorite`() = runTest {
        val share = FakeFileShare("share", listOf(track("Musik/03 Hoppipolla.flac", 3)))
        syncer.syncAdding(db, share)
        val songId = db.libraryDao().observeSongRows().first().single().songId
        FavoritesRepository(db, db.libraryDao(), db.syncDao(), NoScheduler).setFavorite(songId, true)

        share.tracks = listOf(track("Musik/Takk/03 Hoppípolla.flac", 3))
        assertTrue(syncer.sync(share))

        // A new song for the new path (one source never holds the same track twice), which takes over the old one's favorite.
        val song = db.libraryDao().observeSongRows().first().single()
        assertTrue(song.isFavorite)
        assertEquals(listOf("share:Musik/Takk/03 Hoppípolla.flac"), db.mergeDao().getSourcesOfSong(song.songId).map { it.uid })
    }

    @Test
    fun `an emptied share removes nothing at once`() = runTest {
        val share = FakeFileShare("share", tracks(3))
        syncer.syncAdding(db, share)

        share.tracks = emptyList()
        assertFalse(syncer.sync(share))

        assertEquals(3, db.libraryDao().observeSongRows().first().size)
    }

    private fun tracks(count: Int) = (1..count).map { track("Album/%02d.flac".format(it), it) }

    private fun track(remoteId: String, number: Int) = RawTrack(
        remoteId = remoteId,
        title = "Track $number",
        artistDisplay = "Sigur Rós",
        artists = listOf(RawArtist("Sigur Rós")),
        albumTitle = "Takk...",
        albumArtistDisplay = "Sigur Rós",
        albumArtists = listOf(RawArtist("Sigur Rós")),
        trackNumber = number,
        durationMs = 200_000,
        lastModified = 1,
    )

    private class RecordingLongScans : LongScanScheduler {
        val scheduled = mutableListOf<String>()
        val pending = mutableSetOf<String>()
        override fun schedule(sourceId: String) {
            scheduled += sourceId
        }

        override suspend fun isPending(sourceId: String): Boolean = sourceId in pending
    }

    /**
     * Like a WebDAV share: lists everything first, stops before reading more than [MAX_READS] files outside the worker, then
     * reads in batches of two, only what [MusicDataSource.fullScan]'s `isUnchanged` does not know.
     */
    private class FakeLongShare(
        override val sourceId: String,
        private val tracks: List<RawTrack>,
        var failAfterBatches: Int? = null,
    ) : MusicDataSource {
        override val type = SourceType.WEBDAV
        override val displayName = sourceId
        var scans = 0
        var reads = 0

        fun entity() = SourceEntity(sourceId, type, displayName)

        override fun fullScan(): Flow<SourceBatch> = fullScan { _, _ -> false }

        override fun fullScan(isUnchanged: suspend (remoteId: String, lastModified: Long) -> Boolean): Flow<SourceBatch> = flow {
            scans++
            val changed = tracks.filter { !isUnchanged(it.remoteId, it.lastModified!!) }.map { it.remoteId }.toSet()
            val longScan = currentCoroutineContext()[LongScan]
            if (longScan == null && changed.size > MAX_READS) throw LongScanNeededException(sourceId, changed.size)
            longScan?.onPlanned(changed.size)
            tracks.chunked(2).forEachIndexed { index, batch ->
                if (index == failAfterBatches) throw IOException("Wi-Fi gone")
                batch.filter { it.remoteId in changed }.forEach { _ ->
                    reads++
                    longScan?.onRead()
                }
                emit(SourceBatch(batch))
            }
        }

        override suspend fun resolvePlayback(remoteId: String) = PlaybackLocation.LocalFile(Uri.EMPTY)
        override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null

        companion object {
            const val MAX_READS = 2
        }
    }
}
