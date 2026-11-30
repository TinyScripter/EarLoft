package de.kleinabersmart.earloft.core.data.devicesync

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * How far this device's clock is off (`ideas/sync_konzept.md` 2.4): "the newer state wins" only works if the devices agree on
 * the time. Every answer of a sync server brings its time (`Date` header, whole seconds); the median of the last [WINDOW]
 * samples is the offset, so a single slow answer doesn't move it. Times of this device that go into the ledger are corrected by
 * it ([correct]).
 */
@Singleton
class ClockOffset @Inject constructor() {
    private val samples = ArrayDeque<Long>()

    /** Server time minus device time in ms; 0 until a server has answered. */
    @Volatile
    var offsetMs: Long = 0
        private set

    /** The device clock is off by more than [WARN_MS]: the sync status shows a hint. */
    val isFarOff: Boolean get() = abs(offsetMs) > WARN_MS

    /** An answer with [serverTimeMs] arrived at [deviceTimeMs] (device clock). */
    @Synchronized
    fun sample(serverTimeMs: Long, deviceTimeMs: Long) {
        samples.addLast(serverTimeMs - deviceTimeMs)
        while (samples.size > WINDOW) samples.removeFirst()
        val sorted = samples.sorted()
        // The Date header drops the milliseconds: on average the server is half a second further than it says.
        val median = sorted[sorted.size / 2] + 500
        offsetMs = if (abs(median) < TOLERANCE_MS) 0 else median
    }

    /** [deviceTimeMs] as server time. */
    fun correct(deviceTimeMs: Long): Long = deviceTimeMs + offsetMs

    /** Server time [serverTimeMs] as device time (to store it in tables that use the device clock). */
    fun toDevice(serverTimeMs: Long): Long = serverTimeMs - offsetMs

    fun now(): Long = correct(System.currentTimeMillis())

    companion object {
        const val WINDOW = 9

        /** Up to this, the offset counts as 0: the `Date` header only has whole seconds, and the answer takes a moment. */
        const val TOLERANCE_MS = 2_000L
        const val WARN_MS = 5 * 60_000L
    }
}
