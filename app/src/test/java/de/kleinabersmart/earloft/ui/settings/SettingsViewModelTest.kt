package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncSettings
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.DatabaseImporter
import de.kleinabersmart.earloft.core.data.podcast.PodcastDirectorySearch
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.PodcastSettings
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.ArtworkSettings
import de.kleinabersmart.earloft.core.data.repository.LyricsRepository
import de.kleinabersmart.earloft.core.data.repository.LyricsSettings
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.AuthorImages
import de.kleinabersmart.earloft.core.data.spoken.LocalBooks
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.data.sync.LibrarySettings
import de.kleinabersmart.earloft.core.data.sync.LibrarySyncer
import de.kleinabersmart.earloft.core.data.sync.LongScans
import de.kleinabersmart.earloft.core.data.sync.SyncFailure
import de.kleinabersmart.earloft.core.data.sync.SyncSettings
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.DownloadSettings
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.playback.EndlessMixSettings
import de.kleinabersmart.earloft.core.playback.ReplayGainSettings
import de.kleinabersmart.earloft.core.playback.SmartShuffleSettings
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarSettings
import de.kleinabersmart.earloft.core.playback.waveform.SeekBarStyle
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import de.kleinabersmart.earloft.ui.spoken.OpmlImporter
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** The server list in settings with the reason for the last failed sync (review A3, S2). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var sourceDao: SourceDao
    @Inject lateinit var syncer: LibrarySyncer

    @Inject lateinit var serverRepository: ServerRepository
    @Inject lateinit var refresher: LibraryRefresher
    @Inject lateinit var downloadSettings: DownloadSettings
    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject lateinit var syncSettings: SyncSettings
    @Inject lateinit var replayGainSettings: ReplayGainSettings
    @Inject lateinit var endlessMixSettings: EndlessMixSettings
    @Inject lateinit var smartShuffleSettings: SmartShuffleSettings
    @Inject lateinit var seekBarSettings: SeekBarSettings
    @Inject lateinit var themeSettings: ThemeSettings
    @Inject lateinit var librarySettings: LibrarySettings
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var podcastSettings: PodcastSettings
    @Inject lateinit var artworkSettings: ArtworkSettings
    @Inject lateinit var artworkRepository: ArtworkRepository
    @Inject lateinit var lyricsSettings: LyricsSettings
    @Inject lateinit var lyricsRepository: LyricsRepository
    @Inject lateinit var authorImages: AuthorImages
    @Inject lateinit var registry: DataSourceRegistry
    @Inject lateinit var spokenRefresher: SpokenRefresher
    @Inject lateinit var localBooks: LocalBooks
    @Inject lateinit var podcastRefresher: PodcastRefresher
    @Inject lateinit var podcastRepository: PodcastRepository
    @Inject lateinit var opmlImporter: OpmlImporter
    @Inject lateinit var directorySearch: PodcastDirectorySearch
    @Inject lateinit var databaseImporter: DatabaseImporter
    @Inject lateinit var databaseExport: DatabaseExport
    @Inject lateinit var statsRepository: StatsRepository
    @Inject lateinit var deviceSyncSettings: DeviceSyncSettings
    @Inject @ApplicationContext lateinit var context: Context
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope
    @Inject lateinit var audiobookServers: AudiobookshelfServers
    @Inject lateinit var snackbars: Snackbars
    @Inject lateinit var longScans: LongScans
    @Inject lateinit var webDavBookServers: WebDavBookServers

    private val viewModel by lazy {
        SettingsViewModel(
            serverRepository, refresher, downloadSettings, downloadRepository, syncSettings, replayGainSettings, endlessMixSettings,
            smartShuffleSettings, seekBarSettings, themeSettings, librarySettings, spokenSettings, podcastSettings, artworkSettings, artworkRepository,
            lyricsSettings, lyricsRepository, authorImages, registry, spokenRefresher, localBooks, podcastRefresher, podcastRepository, opmlImporter, directorySearch,
            databaseImporter, databaseExport, statsRepository, deviceSyncSettings, context, applicationScope, snackbars, audiobookServers, syncer,
            longScans, webDavBookServers,
        )
    }

    @Before
    fun setUp() = runTest {
        hilt.inject()
        // A sync asks the scan worker whether it has the source; alone, without another test before it, WorkManager isn't set up.
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        sourceDao.upsert(SourceEntity(SERVER_ID, SourceType.SUBSONIC, "Navidrome", baseUrl = "https://music.example/", username = "kal"))
    }

    @Test
    fun `a failed sync shows its reason until the next sync succeeds`() = runTest {
        backgroundScope.launch { viewModel.state.collect {} }

        assertFalse(syncer.syncSafely(FakeSource { throw IOException("timeout") }))
        val failed = awaitReal { viewModel.state.first { it.servers.singleOrNull()?.error != null } }
        assertEquals(SyncFailure.Unreachable("timeout"), failed.servers.single().error)
        assertEquals("Navidrome", failed.servers.single().server.name)

        assertTrue(syncer.syncSafely(FakeSource { emit(SourceBatch(emptyList())) }))
        val synced = awaitReal { viewModel.state.first { it.servers.singleOrNull()?.error == null && !it.isLoading } }
        assertNull(synced.servers.single().error)
    }

    @Test
    fun `the seek bar shows bars until another style is chosen`() = runTest {
        val job = launch { viewModel.state.collect {} }
        assertEquals(SeekBarStyle.BARS, awaitReal { viewModel.state.first { !it.isLoading } }.seekBarStyle)

        viewModel.setSeekBarStyle(SeekBarStyle.PLAIN)

        awaitReal { viewModel.state.first { it.seekBarStyle == SeekBarStyle.PLAIN } }
        job.cancel()
        seekBarSettings.setStyle(SeekBarSettings.DEFAULT)
    }

    @Test
    fun `a long scan shows no progress bar, a short sync does`() = runTest {
        val bars = MutableStateFlow(emptyList<Boolean>())
        backgroundScope.launch { viewModel.state.collect { state -> if (!state.isLoading) bars.update { it + state.isSyncing } } }
        awaitReal { bars.first { it.isNotEmpty() } }

        val long = blockedSync(LongScan())
        awaitReal { syncer.activeSyncs.first { it == 1 } }
        // The bar of a sync appears within milliseconds (see the short sync below).
        awaitReal { delay(BAR_SHOWS_WITHIN_MS) }
        assertFalse("bar during the long scan: ${bars.value}", true in bars.value)
        long.complete(Unit)
        awaitReal { syncer.activeSyncs.first { it == 0 } }

        val short = blockedSync(EmptyCoroutineContext)
        awaitReal { viewModel.state.first { it.isSyncing } }
        short.complete(Unit)
        awaitReal { viewModel.state.first { !it.isSyncing } }
    }

    /** Starts a sync of the server in [context] that waits for the returned signal. */
    private fun TestScope.blockedSync(context: CoroutineContext): CompletableDeferred<Unit> {
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch(Dispatchers.Default + context) {
            syncer.syncSafely(FakeSource { release.await(); emit(SourceBatch(emptyList())) })
        }
        return release
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a database import whose temporary file can't be created fails with a message and doesn't block the next one`() = runTest {
        val texts = MutableStateFlow(emptyList<String>())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { snackbars.messages.collect { m -> texts.update { it + m.text } } }
        val started = context.getString(R.string.settings_db_import_started)
        val failed = context.getString(R.string.settings_db_import_failed)
        val uri = Uri.parse("content://nowhere/import.db")

        val cache = context.cacheDir
        assertTrue(cache.setWritable(false))
        try {
            viewModel.importImportData(uri)
            // review3 Q10: the failure was only logged, and the lock stayed set until the process ended.
            awaitReal { texts.first { failed in it } }
        } finally {
            cache.setWritable(true)
        }

        viewModel.importImportData(uri)
        awaitReal { texts.first { list -> list.count { it == started } == 2 } }
    }

    @Test
    fun `import and exports from or to a file whose permission was taken back report the failure`() = runTest {
        // review5 P44: a SecurityException only went to the log, and the import stayed at "started".
        val revoked = revokedFile(context)
        awaitSnackbar(snackbars, transferMessageText(context.resources, TransferMessage.DatabaseImportFailed)) {
            viewModel.importImportData(revoked)
        }
        awaitSnackbar(snackbars, transferMessageText(context.resources, TransferMessage.DatabaseExportFailed)) {
            viewModel.exportDatabase(revoked)
        }
        awaitSnackbar(snackbars, transferMessageText(context.resources, TransferMessage.ExportFailed)) {
            viewModel.exportOpml(revoked, "Podcasts")
        }
    }

    /** A server whose full sync returns [scan]. */
    private class FakeSource(private val scan: suspend FlowCollector<SourceBatch>.() -> Unit) : MusicDataSource {
        override val sourceId = SERVER_ID
        override val type = SourceType.SUBSONIC
        override val displayName = "Navidrome"
        override fun fullScan(): Flow<SourceBatch> = flow(scan)
        override suspend fun resolvePlayback(remoteId: String): PlaybackLocation = error("not in the test")
        override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
    }

    private companion object {
        const val SERVER_ID = "server-1"
        const val BAR_SHOWS_WITHIN_MS = 500L
    }
}
