package de.kleinabersmart.earloft.core.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LongScansTest {

    private lateinit var scans: LongScans

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        scans = LongScans(context)
    }

    @Test
    fun `once cancel returns, the source's scan no longer counts as pending, other sources keep theirs`() = runBlocking {
        scans.schedule("share")
        scans.schedule("other")
        assertTrue(scans.isPending("share"))

        scans.cancel("share")

        // A sync started right after an edit of the share must not be skipped for the old scan (review of W1b, finding 3).
        assertFalse(scans.isPending("share"))
        assertTrue(scans.isPending("other"))
    }
}
