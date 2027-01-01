package de.kleinabersmart.earloft.core.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Optional
import java.util.UUID

/** Which requests start a music download job that waits in backoff over (review13 R13-1). */
@RunWith(RobolectricTestRunner::class)
class DownloadSchedulerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scheduler = WorkManagerDownloadScheduler(context, DownloadSettings(context), Optional.empty())

    @Before
    fun setUp() {
        val configuration = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                    UnreachableServerWorker(appContext, workerParameters)
            })
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
    }

    @Test
    fun `a request of the user starts a job in backoff over`() = runTest {
        val waiting = jobInBackoff()

        scheduler.enqueueNow()

        assertNotEquals(waiting, jobs().single().id)
    }

    @Test
    fun `opening the app starts a job in backoff over, the start of the process doesn't`() = runTest {
        val waiting = jobInBackoff()

        scheduler.resume()
        assertEquals(waiting, jobs().single().id)

        scheduler.resumeNow()
        assertNotEquals(waiting, jobs().single().id)
    }

    @Test
    fun `an automation is appended behind the job in backoff`() = runTest {
        val waiting = jobInBackoff()

        scheduler.enqueue()

        assertEquals(mapOf(waiting to WorkInfo.State.ENQUEUED), jobs().filter { it.state != WorkInfo.State.BLOCKED }.associate { it.id to it.state })
        assertEquals(2, jobs().size)
    }

    @Test
    fun `a job that waits for its first run stays when the app is opened`() = runTest {
        scheduler.resume()
        val waiting = jobs().single()
        assertEquals("waits for the network", 0, waiting.runAttemptCount)

        scheduler.resumeNow()

        assertEquals(waiting.id, jobs().single().id)
    }

    /** Runs the job once without a reachable server. */
    private suspend fun jobInBackoff(): UUID {
        scheduler.resume()
        val id = jobs().single().id
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(id)
        val job = jobs().single()
        assertEquals(WorkInfo.State.ENQUEUED, job.state)
        assertEquals(1, job.runAttemptCount)
        return id
    }

    private fun jobs(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(WorkManagerDownloadScheduler.WORK_NAME).get()

    private class UnreachableServerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): ListenableWorker.Result = ListenableWorker.Result.retry()
    }
}
