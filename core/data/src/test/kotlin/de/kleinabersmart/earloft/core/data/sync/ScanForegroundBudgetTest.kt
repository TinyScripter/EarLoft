package de.kleinabersmart.earloft.core.data.sync

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ScanForegroundBudgetTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = 1_700_000_000_000L

    private fun budget(sdkInt: Int = Build.VERSION_CODES.VANILLA_ICE_CREAM) = ScanForegroundBudget(context, sdkInt) { now }

    @Test
    fun `scans leave the foreground to downloads after their share of the day and get it back the next day`() {
        val budget = budget()
        assertTrue(budget.allows())

        budget.add(ScanForegroundBudget.BUDGET_MS - 60_000)
        now += HOUR
        assertTrue(budget.allows())
        // Counted by another run of the worker: the time is kept across instances.
        budget().add(60_000)
        assertFalse(budget.allows())

        now += 23 * HOUR
        assertTrue(budget.allows())
        budget.add(60_000)
        assertTrue(budget.allows())
    }

    @Test
    fun `before Android 15 there is no limit to share`() {
        val budget = budget(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

        budget.add(10 * HOUR)

        assertTrue(budget.allows())
    }

    @Test
    fun `a clock set back starts a new day instead of locking scans out for good`() {
        val budget = budget()
        budget.add(ScanForegroundBudget.BUDGET_MS)
        assertFalse(budget.allows())

        now -= HOUR

        assertTrue(budget.allows())
    }

    @Test
    fun `a run in the foreground has to end once it used up the budget, the next one stays in the background`() {
        val run = ScanForegroundTime(budget()) { now }
        assertTrue(run.mayStart())
        run.started()

        now += ScanForegroundTime.COUNT_INTERVAL_MS - 1
        assertFalse(run.due())
        now += 1
        assertTrue(run.due())
        assertTrue(run.count())

        // Long past the two hours in one go (a scan of a huge share): the next count ends it.
        now += ScanForegroundBudget.BUDGET_MS
        assertTrue(run.due())
        assertFalse(run.count())

        val next = ScanForegroundTime(budget()) { now }
        assertFalse(next.mayStart())
        assertTrue("not in the foreground: nothing to end", next.count())
    }

    private companion object {
        const val HOUR = 60 * 60_000L
    }
}
