package de.kleinabersmart.earloft.wear.sync

import android.os.SystemClock
import de.kleinabersmart.earloft.core.wearsync.WearRemoteSubscription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest

/**
 * The watch's subscription at the phone for the remote control (Wear concept 15), once for all observed flows of [PhoneRemote]:
 * runs as long as [active] is collected, subscribes right away and renews every [WearRemoteSubscription.RENEW_MS]. A separate loop
 * per flow would mean several messages per view every renewal (Review V20).
 */
internal class RemoteSubscription(
    /** Whether the phone is connected. */
    connected: Flow<Boolean>,
    /** Sends the subscription; `false` if no phone was reachable. */
    private val send: suspend () -> Boolean,
    scope: CoroutineScope,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    val active: Flow<Unit> = connected
        .distinctUntilChanged()
        // Starts over when the phone is back: the subscription went out right away, not only with the next renewal up to 30 s later
        // (review5 P64).
        .transformLatest<Boolean, Unit> {
            while (true) {
                subscribe()
                delay(WearRemoteSubscription.RENEW_MS)
            }
        }
        .shareIn(scope, SharingStarted.WhileSubscribed())

    /** When the last subscription reached the phone ([elapsedRealtime]); 0 = never. */
    @Volatile private var subscribedAt = 0L

    private val awaiting = MutableStateFlow<Long?>(null)

    /**
     * The phone had forgotten the subscription ([WearRemoteSubscription.TTL_MS] without one) and rewrites its state now: until that
     * report comes, the last one may be minutes old and its position must not be counted on (review5 P64). Ends with a report sampled
     * after the new subscription ([onReport]), or after [AWAIT_REPORT_MS] at the latest.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val awaitingReport: Flow<Boolean> = awaiting
        .transformLatest { since ->
            emit(since != null)
            if (since != null) {
                delay(AWAIT_REPORT_MS)
                awaiting.compareAndSet(since, null)
            }
        }
        .distinctUntilChanged()

    /** A state report from the phone, sampled at [sampledAt] (wall clock of the phone). */
    fun onReport(sampledAt: Long) {
        // A report sampled after the subscription (with some slack between the clocks) is the rewritten one.
        val since = awaiting.value
        if (since != null && sampledAt >= since - CLOCK_SLACK_MS) awaiting.compareAndSet(since, null)
    }

    private suspend fun subscribe() {
        val now = elapsedRealtime()
        val lapsed = now - subscribedAt > WearRemoteSubscription.TTL_MS
        val sentAt = wallClock()
        // Before sending: a quick report must find it to end it.
        if (lapsed) awaiting.value = sentAt
        if (!send()) {
            if (lapsed) awaiting.compareAndSet(sentAt, null)
            return
        }
        subscribedAt = now
    }

    private companion object {
        const val AWAIT_REPORT_MS = 10_000L
        const val CLOCK_SLACK_MS = 5_000L
    }
}
