package de.kleinabersmart.earloft.wear.tile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the last loaded value and waits only a moment for a new one: a cover missing on the watch is fetched from the server, which can
 * take many seconds if it is out of reach. The system would drop a tile that late, and its buttons would seem dead.
 */
internal class PatientLoader<K, V : Any>(
    private val scope: CoroutineScope,
    /** Milliseconds, also running while the watch sleeps. */
    private val now: () -> Long,
    private val load: suspend (K) -> V?,
) {
    private class Entry<K, V>(val key: K) {
        val finished = Job()
        var value: V? = null
        var failedAt: Long? = null

        /** Set by whoever went on without the value; nobody waits for it again then. */
        var onLate: (() -> Unit)? = null
    }

    // Guards the entry's fields too.
    private val lock = Any()
    private var last: Entry<K, V>? = null

    /** The value of [key]; `null` if there is none or it isn't there in time. In the latter case [onLate] is called if it still comes. */
    suspend fun get(key: K, onLate: () -> Unit): V? {
        val (entry, waits) = synchronized(lock) {
            val entry = last?.takeIf { it.key == key && !it.isWorthRetrying() } ?: Entry<K, V>(key).also {
                last = it
                start(it)
            }
            entry to (entry.onLate == null)
        }
        if (waits) withTimeoutOrNull(MAX_WAIT_MS) { entry.finished.join() }
        return synchronized(lock) {
            if (!entry.finished.isCompleted) entry.onLate = onLate
            entry.value
        }
    }

    private fun Entry<K, V>.isWorthRetrying() = failedAt.let { it != null && now() - it >= RETRY_MS }

    private fun start(entry: Entry<K, V>) {
        scope.launch {
            var value: V? = null
            try {
                value = load(entry.key)
            } finally {
                val late = synchronized(lock) {
                    entry.value = value
                    if (value == null) entry.failedAt = now()
                    entry.finished.complete()
                    entry.onLate.takeIf { value != null && last === entry }
                }
                late?.invoke()
            }
        }
    }

    private companion object {
        /** From the watch's storage a cover takes a fraction of this, even right after the start of the process. */
        const val MAX_WAIT_MS = 1_500L

        /** A missing cover isn't asked for again with every tap. */
        const val RETRY_MS = 60_000L
    }
}
