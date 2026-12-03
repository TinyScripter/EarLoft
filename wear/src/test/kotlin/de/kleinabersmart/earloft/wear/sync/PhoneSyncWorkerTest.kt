package de.kleinabersmart.earloft.wear.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** A manifest from the phone whose file can't be read yet (review5 P71, review6 X81). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhoneSyncWorkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val workManager by lazy { WorkManager.getInstance(context) }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    private suspend fun run(synced: Boolean, attempt: Int, laterRound: Int? = null): ListenableWorker.Result =
        TestListenableWorkerBuilder<PhoneSyncWorker>(context)
            .setRunAttemptCount(attempt)
            .apply { laterRound?.let { setInputData(workDataOf(PhoneSyncWorker.KEY_LATER_ROUND to it)) } }
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                        PhoneSyncWorker(appContext, workerParameters) { synced }
                },
            )
            .build()
            .doWork()

    private fun later(): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(PhoneSyncWorker.LATER_WORK_NAME).get().filter { it.state == WorkInfo.State.ENQUEUED }

    @Test
    fun `an unreadable manifest is tried again with the backoff first`() = runTest {
        assertEquals(ListenableWorker.Result.retry(), run(synced = false, attempt = 0))
        assertTrue(later().isEmpty())
    }

    @Test
    fun `after the last attempt a new run follows in a quarter of an hour instead of giving up until the next start`() = runTest {
        assertEquals(ListenableWorker.Result.success(), run(synced = false, attempt = 3))

        val next = later().single()
        assertEquals(TimeUnit.MINUTES.toMillis(PhoneSyncWorker.LATER_DELAY_MINUTES), next.initialDelayMillis)
    }

    @Test
    fun `after about two hours of later runs it waits for the next change or start`() = runTest {
        assertEquals(ListenableWorker.Result.success(), run(synced = false, attempt = 3, laterRound = 7))
        assertEquals("the eighth one", 1, later().size)
        workManager.cancelUniqueWork(PhoneSyncWorker.LATER_WORK_NAME).result.get()

        assertEquals(ListenableWorker.Result.success(), run(synced = false, attempt = 3, laterRound = 8))
        assertTrue(later().isEmpty())
    }

    @Test
    fun `a manifest that could be read plans nothing later`() = runTest {
        assertEquals(ListenableWorker.Result.success(), run(synced = true, attempt = 3))
        assertTrue(later().isEmpty())
    }
}
