package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.entity.SyncCursorEntity
import de.kleinabersmart.earloft.core.network.isAuthRejection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of one exchange with a channel. */
data class ChannelRun(val sent: Int, val adopted: AdoptResult)

/**
 * One exchange with a channel (`sync_konzept.md` 2.6), under [SyncLedger.lock]:
 * 1. record this device's changes ([SyncLedger.refreshLocked]);
 * 2. send what changed since the last exchange and didn't come from this channel, in the first exchange everything (before
 *    fetching: a server without times for its subscriptions then already knows the newest state of this device);
 * 3. fetch, adopt what wins ([SyncApplier.adopt]), retry what waits;
 * 4. let the channel assign what fits only now, and remember how far it got.
 * Until the first exchange has finished, nothing is removed on either side.
 */
@Singleton
class SyncEngine @Inject constructor(
    private val ledger: SyncLedger,
    private val applier: SyncApplier,
    private val dao: DeviceSyncDao,
    private val notifier: Optional<DeviceSyncNotifier> = Optional.empty(),
) {
    suspend fun run(channel: SyncChannel, now: () -> Long = System::currentTimeMillis): ChannelRun = ledger.lock.withLock {
        // Turned off or disconnected while this run waited for the lock: it would write a file or account that was just given up.
        if (!channel.isConnected()) return@withLock ChannelRun(0, AdoptResult(0, 0, 0))
        var cursor = dao.cursor(channel.id) ?: SyncCursorEntity(channel.id)
        try {
            ledger.refreshLocked(now())
            val firstSync = !cursor.firstSyncDone
            // Only for a channel that publishes the whole ledger: dropping them for another one (gpodder) would also take them out of
            // the Drive file, and a device that hadn't read them yet would never learn of the removals (review6 XN1).
            if (firstSync && channel.carriesWholeLedger) ledger.dropOwnTombstonesLocked(channel.id)
            val seq = dao.maxSeq()
            // What came from this channel isn't sent back. Not in the first exchange: the account may be another one than the origin
            // was (a new gpodder server after gpodder.net), and then none of it is there (review6 X18). The same account again has it.
            val knownThere = !firstSync || channel.broughtOwnOrigin()
            val outgoing = dao.recordsAfter(cursor.pushedSeq).filter { !knownThere || it.origin != channel.id }
            // Sending and remembering it belong together: a run cancelled in between (a nudge replacing a run that just left its
            // backoff) would send the same again next time, and gpodder keeps every episode action (review6 XN16).
            cursor = withContext(NonCancellable) {
                val pushedState = channel.push(outgoing, cursor.state, firstSync)
                cursor.copy(pushedSeq = seq, state = pushedState).also { dao.upsertCursor(it) }
            }

            val pulled = channel.pull(cursor.state, firstSync)
            val adopted = applier.adopt(pulled.records.map { it.copy(origin = it.origin.ifEmpty { channel.id }) }, applyDeletions = !firstSync, now())
            // Only what is in the ledger counts as read. If the run breaks off before, the next one fetches it again; a file that is
            // never written again (a month of music that is over) would otherwise be missing here for good.
            cursor = cursor.copy(state = pulled.state)
            dao.upsertCursor(cursor)
            applier.retryPending(now())

            val late = channel.afterApply(cursor.state)
            if (late.records.isNotEmpty()) applier.adopt(late.records, applyDeletions = !firstSync, now())
            cursor = cursor.copy(state = late.state, firstSyncDone = true, lastSuccessAt = now(), lastError = null, lastErrorAt = 0)
            dao.upsertCursor(cursor)
            Log.i(TAG, "${channel.id}: sent ${outgoing.size} changes, $adopted")
            ChannelRun(outgoing.size, adopted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = if (e.needsLogin) ERROR_AUTH else e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            dao.upsertCursor(cursor.copy(lastError = error, lastErrorAt = now()))
            throw e
        }
    }

    /**
     * Forgets everything about the channel (disconnected): a new connection starts as a first exchange. A notice to sign in again
     * no longer applies.
     */
    suspend fun forget(channel: SyncChannel) {
        ledger.lock.withLock { dao.deleteCursor(channel.id) }
        notifier.ifPresent { it.loginFixed(channel.id) }
    }

    companion object {
        /** The server rejected the credentials, or Google needs the user's consent: retrying won't help. */
        val Throwable.needsLogin: Boolean get() = isAuthRejection || this is DriveAuthRequiredException

        /** `sync_cursors.lastError` when the server rejected the credentials. */
        const val ERROR_AUTH = "auth"
        private const val TAG = "SyncEngine"
    }
}
