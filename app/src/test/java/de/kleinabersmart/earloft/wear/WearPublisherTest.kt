package de.kleinabersmart.earloft.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.playback.ReplayGainSettings
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.data.wear.WatchSpoken
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.data.wear.WearSelectionRepository
import de.kleinabersmart.earloft.core.data.wear.WearServerMirror
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.testing.FakeDataClient
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/** What the watch gets once the restore lets go of it (review5 P73). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class WearPublisherTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var selections: WearSelectionRepository
    @Inject lateinit var packets: WatchPackets
    @Inject lateinit var servers: WearServerMirror
    @Inject lateinit var watchSettings: WatchSettingsRepository
    @Inject lateinit var replayGainSettings: ReplayGainSettings
    @Inject lateinit var watchSpoken: WatchSpoken
    @Inject lateinit var audiobookshelf: AudiobookshelfServers
    @Inject lateinit var spokenSettings: SpokenSettings
    @Inject lateinit var database: EarLoftDatabase

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dataClient by lazy { FakeDataClient(context) }
    private val holdsWatch = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        hilt.inject()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun manifestWrites() = dataClient.written.count { it == WearPaths.MANIFEST }

    @Test
    fun `when the hold ends the watch gets the current selections, not those last seen during the hold`() = runBlocking {
        selections.setSelected(WearSelectionKind.FAVORITES, null, true)
        WearPublisher(
            context, dataClient, selections, packets, servers, watchSettings, replayGainSettings, watchSpoken, audiobookshelf, spokenSettings,
            awaitRestore = {}, holdsWatch = holdsWatch, databaseId = { "database" },
        ).start(scope)
        awaitReal { while (manifestWrites() < 1) delay(10.milliseconds) }

        // The restore holds the watch: the selections go (a new database), the manifest built meanwhile has none.
        holdsWatch.value = true
        selections.setSelected(WearSelectionKind.FAVORITES, null, false)
        awaitReal { selections.content().first { it.selections.isEmpty() } }
        // The publisher reads the selections at most every 2 s (WearSelectionRepository.THROTTLE_MS).
        delay(2_500.milliseconds)
        // It brings them back and lets go before the database reports the change: written past Room, which reports nothing by itself.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO wear_selections (`key`, kind, refId, addedAt) VALUES ('favorites', 'FAVORITES', NULL, 1)",
        )
        holdsWatch.value = false
        delay(1_000.milliseconds)

        // The same manifest as before the hold: nothing new, and above all no empty one in between.
        assertEquals(1, manifestWrites())
    }
}
