package de.kleinabersmart.earloft.ui.spoken

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.stats.ServerStatsRepository
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/** The listening statistics of Audiobookshelf servers (review5 P50). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class BookStatsViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var stats: StatsRepository
    @Inject lateinit var serverStats: ServerStatsRepository
    @Inject lateinit var audiobookServers: AudiobookshelfServers
    @Inject lateinit var bookDao: BookDao

    /** The server only reachable at home doesn't answer; the other one fails right away. */
    private val homeAnswers = CompletableDeferred<Boolean>()
    private val asked = CopyOnWriteArrayList<String>()

    private val viewModel by lazy {
        BookStatsViewModel(stats, serverStats, audiobookServers) { serverId ->
            asked += serverId
            if (serverId == HOME) homeAnswers.await() else false
        }
    }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `switching servers doesn't wait for the one that doesn't answer, and shows the state of the one shown`() = runTest {
        bookDao.upsertServer(SpokenServerEntity(serverId = HOME, name = "A at home", baseUrl = "http://192.168.0.2:13378/"))
        bookDao.upsertServer(SpokenServerEntity(serverId = PUBLIC, name = "B public", baseUrl = "https://abs.example.org/"))
        backgroundScope.launch { viewModel.refresh.collect {} }
        backgroundScope.launch { viewModel.servers.collect {} }
        awaitReal { viewModel.selectedServerId.first { it == HOME } }
        awaitReal { viewModel.refresh.first { it == StatsRefresh.RUNNING } }

        viewModel.select(PUBLIC)

        // Its own fetch, not the timeout of the other one first.
        awaitReal { viewModel.refresh.first { it == StatsRefresh.FAILED } }
        assertEquals(listOf(HOME, PUBLIC), asked.toList())

        // Back to the first one: a fetch ended by the switch left no state behind, it is asked again.
        viewModel.select(HOME)
        awaitReal { viewModel.refresh.first { it == StatsRefresh.RUNNING } }
        homeAnswers.complete(true)
        awaitReal { viewModel.refresh.first { it == StatsRefresh.IDLE } }
    }

    private companion object {
        const val HOME = "abs-home"
        const val PUBLIC = "abs-public"
    }
}
