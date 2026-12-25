package de.kleinabersmart.earloft.ui.settings

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.repository.ConnectionResult
import de.kleinabersmart.earloft.core.data.repository.PlexSignIn
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.repository.UnencryptedProbe
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.DownloadSettings
import de.kleinabersmart.earloft.core.download.SharedDownloadLimit
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.MemorySecretStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import org.junit.After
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
import java.util.Optional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import de.kleinabersmart.earloft.core.ui.settings.ServerFormViewModel

/** The form for a new server: a connection test still running when the user discards the form, and a Keystore that refuses the password. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class ServerFormViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var serverRepository: ServerRepository
    @Inject lateinit var downloadSettings: DownloadSettings
    @Inject lateinit var downloads: DownloadRepository
    @Inject lateinit var unencryptedProbe: UnencryptedProbe
    @Inject lateinit var plexSignIn: PlexSignIn
    @Inject lateinit var sourceDao: SourceDao
    @Inject lateinit var secrets: MemorySecretStore

    private val share = MockWebServer()

    /** The share answers the connection test only once this is released. */
    private val answer = CountDownLatch(1)
    private val asked = CountDownLatch(1)

    /** Where the share's folder redirects to with 308, like Caddy from HTTP to HTTPS; `null` = it answers itself. */
    @Volatile
    private var movedTo: String? = null

    @Before
    fun setUp() {
        hilt.inject()
        share.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked.countDown()
                answer.await(5, TimeUnit.SECONDS)
                val path = request.url.encodedPath
                movedTo?.takeIf { path == "/share/" }?.let { return MockResponse.Builder().code(308).addHeader("Location", it).build() }
                return MockResponse.Builder()
                    .code(207)
                    .headers(headersOf("Content-Type", "text/xml; charset=UTF-8"))
                    .body(folder(path))
                    .build()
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
    fun `without discarding, the answer adds the server`() = runBlocking {
        val viewModel = newServerForm()

        viewModel.save()
        assertTrue("the test reached the share", asked.await(5, TimeUnit.SECONDS))
        answer.countDown()

        assertEquals(listOf(share.url("/share/").toString()), addedOrResult(viewModel))
        assertTrue(viewModel.state.value.done)
    }

    @Test
    fun `discarding a new server while its connection test runs does not add it`() = runBlocking {
        val viewModel = newServerForm()

        viewModel.save()
        assertTrue("the test reached the share", asked.await(5, TimeUnit.SECONDS))
        assertTrue(viewModel.state.value.isBusy)
        // "Discard" in the dialog: back to the list of types.
        viewModel.backToTypeChoice()
        answer.countDown()

        // An answer that would still be taken over adds the server within this time (see the test above).
        assertNull(addedOrResult(viewModel))
        val state = viewModel.state.value
        assertEquals(emptyList<String>(), sourceDao.getServers().map { it.baseUrl })
        assertFalse(state.done)
        assertFalse(state.isBusy)
        assertNull(state.result)
        assertTrue(state.choosesType)
    }

    @Test
    fun `a keystore that refuses the password adds nothing and says so`() = runBlocking {
        secrets.refuseWrites = true
        answer.countDown()
        val viewModel = newServerForm()

        viewModel.save()

        assertEquals(emptyList<String>(), addedOrResult(viewModel))
        val state = viewModel.state.value
        assertEquals(ConnectionResult.SecretNotStored, state.result)
        assertFalse(state.isBusy)
        assertFalse(state.done)
    }

    @Test
    fun `a share that redirects is stored at the address it answers at`() = runBlocking {
        movedTo = "/music/"
        answer.countDown()
        val viewModel = newServerForm()

        viewModel.save()

        // The password only goes to exactly the stored address; stored as typed, every stream would run into the redirect.
        assertEquals(listOf(share.url("/music/").toString()), addedOrResult(viewModel))
    }

    @Test
    fun `under the car's shared limit whole servers are neither offered nor saved for download`() = runBlocking {
        answer.countDown()
        val viewModel = newServerForm(Optional.of(SharedDownloadLimit.CAR))
        assertFalse(viewModel.state.value.autoDownloadOffered)
        // Discarding the form and choosing a type again doesn't bring the switch back.
        viewModel.backToTypeChoice()
        assertFalse(viewModel.state.value.autoDownloadOffered)

        val saving = newServerForm(Optional.of(SharedDownloadLimit.CAR))
        saving.onAutoDownloadChange(true)
        saving.save()

        assertEquals(1, addedOrResult(saving)?.size)
        assertEquals(emptySet<String>(), downloadSettings.autoDownloadServers.first())
    }

    @Test
    fun `without a shared limit the switch is offered and saved`() = runBlocking {
        answer.countDown()
        val viewModel = newServerForm()
        assertTrue(viewModel.state.value.autoDownloadOffered)
        viewModel.onAutoDownloadChange(true)

        viewModel.save()

        assertEquals(1, addedOrResult(viewModel)?.size)
        assertEquals(sourceDao.getServers().map { it.sourceId }.toSet(), downloadSettings.autoDownloadServers.first())
    }

    /** The addresses of the servers once the form is done or shows a result; `null` if neither happens in time. */
    private suspend fun addedOrResult(viewModel: ServerFormViewModel): List<String>? = withTimeoutOrNull(TAKEN_OVER_WITHIN) {
        while (!viewModel.state.value.done && viewModel.state.value.result == null) delay(50.milliseconds)
        sourceDao.getServers().mapNotNull { it.baseUrl }
    }

    private fun newServerForm(sharedLimit: Optional<SharedDownloadLimit> = Optional.empty()) = ServerFormViewModel(
        SavedStateHandle(), serverRepository, downloadSettings, downloads, unencryptedProbe, plexSignIn, sharedLimit, null,
    ).apply {
        onTypeChange(SourceType.WEBDAV)
        onUrlChange(share.url("/share/").toString())
        onUsernameChange("claude")
        onPasswordChange("secret")
        onAllowHttpChange(true)
    }

    private companion object {
        val TAKEN_OVER_WITHIN = 5.seconds

        fun folder(path: String) =
            """<?xml version="1.0" encoding="UTF-8"?><D:multistatus xmlns:D="DAV:"><D:response><D:href>$path</D:href>""" +
                """<D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status>""" +
                """</D:propstat></D:response></D:multistatus>"""
    }
}
