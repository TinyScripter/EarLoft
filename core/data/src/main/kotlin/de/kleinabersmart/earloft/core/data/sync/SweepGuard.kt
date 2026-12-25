package de.kleinabersmart.earloft.core.data.sync

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Second opinion before the sweep of media on the device (review G6). While Android rebuilds its media index (after an
 * update) the MediaStore delivers a valid but empty or incomplete list; the sweep would delete songs with their history and
 * playlist entries, books and episodes with their progress. A music server whose share is not mounted, or whose music library
 * is hidden from the account, answers the same way without an error (review P2). A drop to nothing or by more than half is
 * therefore only applied when a later scan, at least [CONFIRM_AFTER_MS] after the first, still sees it.
 *
 * For a server that later scan has to follow within [SERVER_MAX_GAP_MS] of the one before it: an unrelated outage on another
 * night is no confirmation of the first (review6 X47). A drop to nothing is only confirmed by a scan while the app is used, not
 * by one in the background: a share that sleeps at night is still asleep half an hour later, and a server that really lost its
 * whole library is rare (review6 XN12). The background scan may still lift the drop when the list is back.
 *
 * A drop the user caused is no reason to wait: after pointing a share to another folder ([expectChange]) the next complete scan
 * may remove any part of what is known; a drop to nothing still needs the second opinion.
 */
@Singleton
class SweepGuard @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /**
     * May [area] sweep now? [known]: entries in the database before the scan, [listed]: entries the scan saw. [maxGapMs]: how long
     * after the last scan that saw the drop a later one still confirms it (`null` = any time). [background]: a scan nobody started,
     * which does not confirm a drop to nothing.
     */
    @Synchronized
    fun allows(
        area: String,
        known: Int,
        listed: Int,
        nowMs: Long = System.currentTimeMillis(),
        maxGapMs: Long? = null,
        background: Boolean = false,
    ): Boolean {
        val pendingSince = prefs.getLong(area, 0).takeIf { it > 0 }
        val lastSeen = prefs.getLong(area + LAST_SEEN_SUFFIX, 0).takeIf { it > 0 } ?: pendingSince
        val expected = prefs.getBoolean(area + EXPECTED_SUFFIX, false)
        val (allowed, next) = decide(known, listed, pendingSince, nowMs, lastSeen, maxGapMs, background, expected)
        if (!allowed) Log.w(TAG, "$area: $listed of $known entries seen, removal postponed")
        if (allowed && expected) Log.i(TAG, "$area: $listed of $known entries seen after a change by the user, removed without waiting")
        if (next != pendingSince || next != null || (allowed && expected)) {
            prefs.edit {
                if (next == null) {
                    remove(area)
                    remove(area + LAST_SEEN_SUFFIX)
                } else {
                    putLong(area, next)
                    putLong(area + LAST_SEEN_SUFFIX, nowMs)
                }
                // Used up by the scan that swept; one that saw nothing at all leaves it for the next.
                if (allowed) remove(area + EXPECTED_SUFFIX)
            }
        }
        return allowed
    }

    /**
     * The user pointed [area] to other content (another folder of a share): the next complete scan sees fewer entries for a reason
     * and may remove them right away, unless it sees none at all. A drop waiting for its confirmation is forgotten.
     */
    @Synchronized
    fun expectChange(area: String) {
        prefs.edit {
            putBoolean(area + EXPECTED_SUFFIX, true)
            remove(area)
            remove(area + LAST_SEEN_SUFFIX)
        }
    }

    /** Is a drop of [area] waiting for its confirmation? Changes nothing. */
    @Synchronized
    fun isPending(area: String): Boolean = prefs.getLong(area, 0) > 0

    companion object {
        private const val TAG = "SweepGuard"
        private const val PREFS = "sweep_guard"
        private const val LAST_SEEN_SUFFIX = ".last_seen"
        private const val EXPECTED_SUFFIX = ".expected"

        /** The index rebuild after an update takes minutes; two scans right after each other confirm nothing. */
        const val CONFIRM_AFTER_MS = 30L * 60 * 1000

        /** The follow-up scan of a server comes this long after the first (a little more than [CONFIRM_AFTER_MS]). */
        const val FOLLOW_UP_MS = 31L * 60 * 1000

        /** A server's drop is only confirmed by a scan this soon after the last one that saw it (review6 X47). */
        const val SERVER_MAX_GAP_MS = 6L * 60 * 60 * 1000

        const val SERVER_AREA_PREFIX = "server:"

        /** The area of the full scan of the server [sourceId]. */
        fun serverArea(sourceId: String): String = SERVER_AREA_PREFIX + sourceId

        /** Of [known] entries nothing or less than half is [listed]. */
        internal fun drops(known: Int, listed: Int): Boolean = known > 0 && (listed == 0 || (known - listed) * 2 > known)

        /**
         * Whether to sweep, and the start of a pending drop to remember (`null` = none). [lastSeenMs]: the last scan that saw the
         * pending drop; with [maxGapMs] a gap longer than that starts the waiting anew. [background]: a drop to nothing stays
         * pending, the time of the observation moves on. [expected]: the user changed what the area holds ([expectChange]).
         */
        internal fun decide(
            known: Int,
            listed: Int,
            pendingSince: Long?,
            nowMs: Long,
            lastSeenMs: Long? = null,
            maxGapMs: Long? = null,
            background: Boolean = false,
            expected: Boolean = false,
        ): Pair<Boolean, Long?> {
            val drops = drops(known, listed)
            val stale = pendingSince != null && maxGapMs != null && nowMs - (lastSeenMs ?: pendingSince) > maxGapMs
            return when {
                !drops -> true to null
                expected && listed > 0 -> true to null
                stale -> false to nowMs
                background && listed == 0 -> false to (pendingSince ?: nowMs)
                pendingSince != null && nowMs - pendingSince >= CONFIRM_AFTER_MS -> true to null
                else -> false to (pendingSince ?: nowMs)
            }
        }
    }
}
