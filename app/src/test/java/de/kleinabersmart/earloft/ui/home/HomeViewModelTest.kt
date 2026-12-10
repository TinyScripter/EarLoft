package de.kleinabersmart.earloft.ui.home

import android.graphics.Bitmap
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.sync.LibrarySyncer
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.datasource.LongScan
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** Home while the scan worker reads a file share: no progress bar, but an empty library says it is being filled. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class HomeViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var libraryRepository: LibraryRepository
    @Inject lateinit var syncer: LibrarySyncer
    @Inject lateinit var sourceDao: SourceDao

    private val viewModel by lazy { HomeViewModel(libraryRepository, syncer) }

    @Before
    fun setUp() = runTest {
        hilt.inject()
        sourceDao.upsert(SourceEntity(SHARE_ID, SourceType.WEBDAV, "Music", baseUrl = "https://nas.example/music/", username = "kal"))
    }

    @Test
    fun `a long scan of an empty library shows the syncing hint without the bar`() = runTest {
        val states = MutableStateFlow(emptyList<HomeUiState>())
        backgroundScope.launch { viewModel.state.collect { state -> if (!state.isLoading) states.update { it + state } } }
        awaitReal { states.first { it.isNotEmpty() } }

        val release = CompletableDeferred<Unit>()
        backgroundScope.launch(Dispatchers.Default + LongScan()) {
            syncer.syncSafely(FakeShare { release.await(); emit(SourceBatch(emptyList())) })
        }
        val scanning = awaitReal { viewModel.state.first { it.isScanning } }
        assertTrue(scanning.isEmpty)
        // The bar of a sync appears within milliseconds; give it the time it would need.
        awaitReal { delay(BAR_SHOWS_WITHIN_MS) }
        assertFalse("bar during the long scan", states.value.any { it.isSyncing })

        release.complete(Unit)
        awaitReal { viewModel.state.first { !it.isScanning } }
        assertFalse(states.value.any { it.isSyncing })
    }

    /** A file share whose full sync returns [scan]. */
    private class FakeShare(private val scan: suspend FlowCollector<SourceBatch>.() -> Unit) : MusicDataSource {
        override val sourceId = SHARE_ID
        override val type = SourceType.WEBDAV
        override val displayName = "Music"
        override fun fullScan(): Flow<SourceBatch> = flow(scan)
        override suspend fun resolvePlayback(remoteId: String): PlaybackLocation = error("not in the test")
        override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? = null
    }

    private companion object {
        const val SHARE_ID = "share-1"
        const val BAR_SHOWS_WITHIN_MS = 500L
    }
}
