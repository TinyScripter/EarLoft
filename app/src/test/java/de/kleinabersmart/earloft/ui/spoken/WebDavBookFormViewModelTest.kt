package de.kleinabersmart.earloft.ui.spoken

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.entity.WebDavBookServerEntity
import de.kleinabersmart.earloft.core.model.WEBDAV_BOOK_PREFIX
import de.kleinabersmart.earloft.core.ui.spoken.WebDavBookFormViewModel
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.MemorySecretStore
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/** Removing an audiobook share while a sync of it still waits for the server (review11 R11-8). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class WebDavBookFormViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var servers: WebDavBookServers
    @Inject lateinit var refresher: SpokenRefresher
    @Inject lateinit var serverRepository: ServerRepository
    @Inject lateinit var bookDao: BookDao
    @Inject lateinit var secrets: MemorySecretStore

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    private val share = MockWebServer()

    /** The share answers the sync only once this is released. */
    private val answer = CountDownLatch(1)
    private val asked = CountDownLatch(1)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        hilt.inject()
        share.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked.countDown()
                answer.await(5, TimeUnit.SECONDS)
                return MockResponse.Builder().code(503).build()
            }
        }
        share.start()
    }

    @After
    fun tearDown() {
        answer.countDown()
        share.close()
    }

    @Test
    fun `removing finishes with the password even if the form is left while a sync holds the share`() = runBlocking {
        val viewModel = formWithRunningSync()

        viewModel.remove()

        assertTrue(viewModel.state.value.isBusy)
        assertFalse(viewModel.state.value.canSubmit)
        assertNotNull(bookDao.webDavServer(ID))
        viewModel.viewModelScope.cancel()
        answer.countDown()

        awaitReal { while (bookDao.webDavServer(ID) != null || secrets.get(PASSWORD_KEY) != null) delay(20.milliseconds) }
        assertNull(secrets.get(PASSWORD_KEY))
    }

    @Test
    fun `the open form closes once the share is gone`() = runBlocking {
        val viewModel = formWithRunningSync()

        viewModel.remove()
        assertFalse(viewModel.state.value.done)
        answer.countDown()

        awaitReal { while (!viewModel.state.value.done) delay(20.milliseconds) }
        assertNull(bookDao.webDavServer(ID))
    }

    private suspend fun formWithRunningSync(): WebDavBookFormViewModel {
        bookDao.upsertWebDavServer(WebDavBookServerEntity(ID, "Books", share.url("/share/").toString(), "anna"))
        secrets.put(PASSWORD_KEY, "secret")
        val viewModel = WebDavBookFormViewModel(SavedStateHandle(), servers, refresher, serverRepository, applicationScope, ID)
        awaitReal { while (viewModel.state.value.isLoading) delay(20.milliseconds) }
        refresher.refreshServer(ID)
        assertTrue("the sync reached the share", asked.await(5, TimeUnit.SECONDS))
        return viewModel
    }

    private companion object {
        const val ID = WEBDAV_BOOK_PREFIX + "share"
        val PASSWORD_KEY = DataSourceRegistry.passwordKey(ID)
    }
}
