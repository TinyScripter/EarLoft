package de.kleinabersmart.earloft.core.data.devicesync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * How far this device's clock is off (`sync_konzept.md` 2.4): "the newer state wins" only works if the devices agree on
 * the time. Every answer of a sync server brings its time (`Date` header, whole seconds); the median of the last [WINDOW]
 * samples is the offset, so a single slow answer doesn't move it. Times of this device that go into the ledger are corrected by
 * it ([correct]).
 *
 * The offset lives in memory only; [DeviceSync] keeps the last one in the settings and hands it back with [restore]: a run in a
 * new process (the worker) records its changes before the first server has answered, and those must not go in uncorrected
 * (review6 X20).
 */
@Singleton
class ClockOffset @Inject constructor() {
    private val samples = ArrayDeque<Long>()
    private val current = MutableStateFlow(0L)

    /** A server has answered in this process: the offset is measured, not one restored from an earlier run. */
    private val measured = MutableStateFlow(false)

    /** Server time minus device time in ms; 0 until a server has answered (or [restore] was called). */
    val offsetMs: Long get() = current.value

    /** [offsetMs] as it changes. */
    val offset: StateFlow<Long> = current.asStateFlow()

    /**
     * The device clock is off by more than [WARN_MS]: the sync status shows a hint. Only once measured in this process: a restored
     * offset corrects the times, but it may be stale since the clock was set right (review6 9.3, X20).
     */
    val isFarOff: Boolean get() = measured.value && abs(offsetMs) > WARN_MS

    /** [isFarOff] as it changes. */
    val farOff: Flow<Boolean> get() = combine(current, measured) { offset, measured -> measured && abs(offset) > WARN_MS }

    /** An answer with [serverTimeMs] arrived at [deviceTimeMs] (device clock). */
    @Synchronized
    fun sample(serverTimeMs: Long, deviceTimeMs: Long) {
        samples.addLast(serverTimeMs - deviceTimeMs)
        while (samples.size > WINDOW) samples.removeFirst()
        val sorted = samples.sorted()
        // The Date header drops the milliseconds: on average the server is half a second further than it says.
        val median = sorted[sorted.size / 2] + 500
        current.value = if (abs(median) < TOLERANCE_MS) 0 else median
        measured.value = true
    }

    /** Takes over the [offsetMs] of an earlier run, as long as no server has answered in this process. */
    @Synchronized
    fun restore(offsetMs: Long) {
        if (samples.isEmpty()) current.value = offsetMs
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
