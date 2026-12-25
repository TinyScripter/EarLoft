package de.kleinabersmart.earloft.automotive.settings

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.automotive.testing.MemorySecretStore
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.devicesync.ClockOffset
import de.kleinabersmart.earloft.core.data.devicesync.DeviceIdentity
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSyncSettings
import de.kleinabersmart.earloft.core.data.devicesync.DriveAuth
import de.kleinabersmart.earloft.core.data.devicesync.DriveChannel
import de.kleinabersmart.earloft.core.data.pairing.PairingCode
import de.kleinabersmart.earloft.core.data.pairing.PairingCrypto
import de.kleinabersmart.earloft.core.data.pairing.PairingPackage
import de.kleinabersmart.earloft.core.data.pairing.PairingTransfer
import de.kleinabersmart.earloft.core.data.source.DataSourceRegistry
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.drive.DriveApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/** The car's pairing page (concept 18.4a, 18.9) against a Drive folder in memory. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class CarPairingViewModelTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var settings: DeviceSyncSettings
    @Inject lateinit var identity: DeviceIdentity
    @Inject lateinit var syncDao: DeviceSyncDao
    @Inject lateinit var clock: ClockOffset
    @Inject lateinit var pairingPackage: PairingPackage
    @Inject lateinit var userData: UserDataBackup
    @Inject lateinit var sourceDao: SourceDao
    @Inject lateinit var secrets: MemorySecretStore

    private val server = MockWebServer()
    private val drive = FakeDrive()

    /** What Google gives this app; `null`: it wants the user's consent. */
    @Volatile
    private var token: String? = "token"

    private val viewModel by lazy {
        val auth = object : DriveAuth {
            override suspend fun token(): String? = this@CarPairingViewModelTest.token
            override suspend fun clearToken(token: String) = Unit
        }
        val channel = DriveChannel(DriveApi(OkHttpClient(), server.url("/")), auth, settings, identity, syncDao, clock)
        CarPairingViewModel(PairingTransfer(channel), pairingPackage, identity)
    }

    @Before
    fun setUp() = runTest {
        hilt.inject()
        server.dispatcher = drive
        server.start()
        settings.setDriveEnabled(true)
        // As at app start: the import waits for it.
        userData.start()
    }

    @After
    fun tearDown() {
        drive.removalAllowed.countDown()
        server.close()
    }

    @Test
    fun `without the Drive sync there is no code`() = runTest {
        settings.setDriveEnabled(false)

        viewModel.run()

        assertEquals(CarPairingState.DriveOff, viewModel.state.value)
    }

    @Test
    fun `withdrawn access asks for Drive instead of waiting as offline`() = runTest {
        token = null

        viewModel.run()

        assertEquals(CarPairingState.DriveOff, viewModel.state.value)
    }

    @Test
    fun `access withdrawn while the code is shown ends the waiting`() = runTest {
        val page = showPage()
        awaitCode()

        token = null

        awaitState<CarPairingState.DriveOff>()
        withContext(Dispatchers.Default) { withTimeout(5.seconds) { page.join() } }
    }

    @Test
    fun `the page back on screen goes on with its code, offline or not`() = runTest {
        val first = showPage()
        val code = awaitCode()
        assertFalse(code.offline)
        first.cancelAndJoin()

        drive.down = true
        showPage()

        val offline = awaitState<CarPairingState.ShowingCode> { it.offline }
        assertEquals(code.uri, offline.uri)
        drive.down = false
        assertEquals(code.uri, awaitState<CarPairingState.ShowingCode> { !it.offline }.uri)
    }

    @Test
    fun `the phone's package is adopted and removed from Drive`() = runTest {
        val phonePackage = packageWithServer()
        showPage()

        upload(awaitCode(), phonePackage)

        val done = awaitState<CarPairingState.Done>()
        assertEquals(1, done.result.counts.musicServers)
        assertTrue(drive.files.isEmpty())
    }

    @Test
    fun `leaving the page doesn't stop an adoption halfway`() = runTest {
        val phonePackage = packageWithServer()
        val page = showPage()
        val code = awaitCode()
        drive.holdRemoval = true
        upload(code, phonePackage)
        withContext(Dispatchers.IO) { assertTrue(drive.removalAsked.await(5, TimeUnit.SECONDS)) }

        page.cancel()
        drive.removalAllowed.countDown()

        awaitState<CarPairingState.Done>()
        assertTrue(drive.files.isEmpty())
    }

    @Test
    fun `the page rebuilt during the adoption doesn't start a second one`() = runTest {
        val phonePackage = packageWithServer()
        showPage()
        val code = awaitCode()
        drive.holdRemoval = true
        upload(code, phonePackage)
        withContext(Dispatchers.IO) { assertTrue(drive.removalAsked.await(5, TimeUnit.SECONDS)) }

        val rebuilt = showPage()
        withContext(Dispatchers.Default) { withTimeout(3.seconds) { rebuilt.join() } }
        assertEquals(CarPairingState.Importing, viewModel.state.value)

        drive.removalAllowed.countDown()
        awaitState<CarPairingState.Done>()
    }

    @Test
    fun `a new code names the Drive account although Drive was out of reach for the first one`() = runTest {
        drive.down = true
        showPage()
        val first = awaitCode()
        assertNull(first.account)
        assertNull(PairingCode.parse(first.uri)!!.accountHash)

        drive.down = false
        assertEquals(first.uri, awaitState<CarPairingState.ShowingCode> { !it.offline }.uri)
        // The first code has run out.
        viewModel.clock = { System.currentTimeMillis() + 11 * 60_000 }

        val second = awaitState<CarPairingState.ShowingCode> { it.uri != first.uri }
        assertEquals("someone@example.org", second.account)
        assertEquals(PairingCode.accountHash("someone@example.org"), PairingCode.parse(second.uri)!!.accountHash)
    }

    @Test
    fun `an unreadable package fails, goes from Drive and allows a new try with a new code`() = runTest {
        showPage()
        val code = awaitCode()
        drive.add("pairing-" + PairingCode.parse(code.uri)!!.idText, ByteArray(200))

        awaitState<CarPairingState.Failed>()
        assertTrue(drive.files.isEmpty())

        viewModel.restart()
        assertEquals(CarPairingState.Checking, viewModel.state.value)
        showPage()
        assertNotEquals(code.uri, awaitCode().uri)
    }

    @Test
    fun `credentials that can't be stored fail the pairing, not the app`() = runTest {
        val phonePackage = packageWithServer()
        showPage()
        val code = awaitCode()
        secrets.failure = IllegalStateException("key store broken")

        upload(code, phonePackage)

        awaitState<CarPairingState.Failed>()
        assertTrue(drive.files.isEmpty())
    }

    /** As the page does while it is on screen; [Job.cancel] is the page going. The pause between two questions passes at once. */
    private fun TestScope.showPage(): Job = backgroundScope.launch { viewModel.run() }

    private suspend fun awaitCode(): CarPairingState.ShowingCode = awaitState { true }

    /** In real time: Drive and the database don't run on the test's clock. */
    private suspend inline fun <reified T : CarPairingState> awaitState(crossinline condition: (T) -> Boolean = { true }): T =
        withContext(Dispatchers.Default) { withTimeout(15.seconds) { viewModel.state.first { it is T && condition(it) } as T } }

    /** What a phone with one music server hands over. */
    private suspend fun packageWithServer(): ByteArray {
        sourceDao.upsert(SourceEntity(sourceId = "nav", type = SourceType.SUBSONIC, name = "Navidrome", baseUrl = "http://127.0.0.1:1/", username = "me"))
        secrets.put(DataSourceRegistry.passwordKey("nav"), "password")
        return pairingPackage.export()
    }

    private fun upload(shown: CarPairingState.ShowingCode, contents: ByteArray) {
        val code = PairingCode.parse(shown.uri)!!
        drive.add("pairing-" + code.idText, PairingCrypto.seal(contents, code))
    }

    /** The app folder of Drive, as far as the pairing uses it. */
    private class FakeDrive : Dispatcher() {
        class StoredFile(val name: String, val bytes: ByteArray)

        val files = ConcurrentHashMap<String, StoredFile>()

        @Volatile
        var down = false

        /** A removal waits for [removalAllowed]. */
        @Volatile
        var holdRemoval = false
        val removalAsked = CountDownLatch(1)
        val removalAllowed = CountDownLatch(1)

        fun add(name: String, bytes: ByteArray) {
            files["file-${files.size + 1}"] = StoredFile(name, bytes)
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (down) return MockResponse.Builder().code(503).build()
            val path = request.url.encodedPath
            val id = path.substringAfterLast('/')
            return when {
                path == "/drive/v3/about" -> json("""{"user":{"emailAddress":"someone@example.org"}}""")
                request.method == "DELETE" -> {
                    removalAsked.countDown()
                    if (holdRemoval) removalAllowed.await(5, TimeUnit.SECONDS)
                    MockResponse.Builder().code(if (files.remove(id) != null) 204 else 404).build()
                }
                path == "/drive/v3/files" -> json(
                    files.entries.joinToString(",", """{"files":[""", "]}") { (id, file) ->
                        """{"id":"$id","name":"${file.name}","modifiedTime":"${Instant.now()}"}"""
                    },
                )
                else -> files[id]?.let { MockResponse.Builder().body(Buffer().write(it.bytes)).build() } ?: MockResponse.Builder().code(404).build()
            }
        }

        private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    }
}
