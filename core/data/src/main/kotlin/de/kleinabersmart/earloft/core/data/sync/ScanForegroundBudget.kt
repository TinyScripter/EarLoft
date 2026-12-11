package de.kleinabersmart.earloft.core.data.sync

import android.content.Context
import android.os.Build
import androidx.core.content.edit

/**
 * The foreground time long scans may take ([LibraryScanWorker]). From Android 15 all foreground services of the type `dataSync` of
 * an app share six hours a day; used up, none starts until the app is opened again, and the downloads of music, books and episodes
 * need them too. Scans therefore get [BUDGET_MS] per day and then go on as normal jobs in steps. A fixed day from the first count
 * on, not a sliding one: that is enough to leave the downloads the larger part. Before Android 15 there is no such limit.
 */
internal class ScanForegroundBudget(
    context: Context,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun allows(): Boolean = sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM || used(clock()) < BUDGET_MS

    fun add(ms: Long) {
        if (ms <= 0) return
        val now = clock()
        val start = prefs.getLong(KEY_START, 0)
        prefs.edit {
            if (expired(start, now)) {
                putLong(KEY_START, now)
                putLong(KEY_USED, ms)
            } else {
                putLong(KEY_USED, prefs.getLong(KEY_USED, 0) + ms)
            }
        }
    }

    private fun used(now: Long): Long {
        val start = prefs.getLong(KEY_START, 0)
        return if (expired(start, now)) 0 else prefs.getLong(KEY_USED, 0)
    }

    /** Also a clock set back before the start. */
    private fun expired(start: Long, now: Long) = now - start >= DAY_MS || now < start

    companion object {
        const val BUDGET_MS = 2 * 60 * 60_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val PREFS = "library_scan_foreground"
        private const val KEY_START = "day_start"
        private const val KEY_USED = "used_ms"
    }
}

/**
 * The foreground time of one run of [LibraryScanWorker], counted into [budget] along the way: a process that is ended takes the
 * time along otherwise. A run that uses up the budget while in the foreground has to end (review8 I3): WorkManager offers no way
 * back from the foreground, and the next run goes on as a normal job.
 */
internal class ScanForegroundTime(
    private val budget: ScanForegroundBudget,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Since when the time not yet counted runs; 0 = not in the foreground. */
    private var since = 0L

    /** Whether the run may go into the foreground: once there, it stays until [count] says otherwise. */
    fun mayStart(): Boolean = since != 0L || budget.allows()

    fun started() {
        if (since == 0L) since = clock()
    }

    /** Whether [COUNT_INTERVAL_MS] passed since the last count. */
    fun due(): Boolean = since != 0L && clock() - since >= COUNT_INTERVAL_MS

    /** Adds the time since the last count to [budget]. @return `false` if the run is in the foreground and the budget is used up. */
    fun count(): Boolean {
        if (since == 0L) return true
        val now = clock()
        budget.add(now - since)
        since = now
        return budget.allows()
    }

    companion object {
        const val COUNT_INTERVAL_MS = 60_000L
    }
}
