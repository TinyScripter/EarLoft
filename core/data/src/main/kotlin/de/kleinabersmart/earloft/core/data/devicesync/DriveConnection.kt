package de.kleinabersmart.earloft.core.data.devicesync

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Turning the sync via Google Drive on and off (`sync_konzept.md` 4.1, 4.3). The consent itself is asked for by the UI. */
@Singleton
class DriveConnection @Inject constructor(
    private val settings: DeviceSyncSettings,
    private val engine: SyncEngine,
    private val channel: DriveChannel,
    private val ledger: SyncLedger,
) {
    /** After the user agreed: the next exchange is a first one (nothing is removed on either side). */
    suspend fun enable() {
        engine.forget(channel)
        settings.setDriveEnabled(true)
    }

    /**
     * Turns it off; with [deleteOwnFile] this device's file goes as well (the others keep theirs). `false` if the file was to go and
     * could not be deleted (no network, access revoked): syncing is off all the same, and the file stays in Drive.
     *
     * The file is deleted under the lock of the sync after it was turned off: a run that is going on has finished by then, and one
     * that was waiting finds the channel off ([SyncEngine.run]); otherwise it would write the file anew (review6 X19).
     */
    suspend fun disable(deleteOwnFile: Boolean): Boolean {
        var deleted = true
        ledger.lock.withLock {
            settings.setDriveEnabled(false)
            if (deleteOwnFile) deleted = try {
                channel.deleteOwnFile()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The own file was not deleted", e)
                false
            }
        }
        engine.forget(channel)
        return deleted
    }

    /** Deletes the files of all devices and turns it off here; the others write theirs anew while they stay on. */
    suspend fun deleteAll() {
        // Under the lock like [disable]: a run of this device would write its file again right after.
        ledger.lock.withLock {
            channel.deleteAll()
            settings.setDriveEnabled(false)
        }
        engine.forget(channel)
    }

    /** When [refreshAccount] last asked on its own, not right after a consent (`elapsedRealtime`). */
    @Volatile
    private var accountAskedAt = Long.MIN_VALUE

    /**
     * Asks Drive for the Google account (e-mail address) and keeps it to show it (review6 X25). Without it, nothing is shown: the
     * authorization has no e-mail in it, the scope only covers the app's folder. Right after a consent ([consented]) the account
     * shown so far is forgotten first: it may have been given for another one, and a failed question would leave the old one
     * standing. Otherwise asked at most every [ACCOUNT_RETRY_MS]: every opening of the sync page asked again while it is unknown
     * (review6 9.3).
     */
    suspend fun refreshAccount(consented: Boolean = false, now: Long = SystemClock.elapsedRealtime()) {
        if (consented) {
            settings.setDriveAccount(null)
        } else {
            if (accountAskedAt != Long.MIN_VALUE && now - accountAskedAt < ACCOUNT_RETRY_MS) return
            accountAskedAt = now
        }
        val email = try {
            channel.accountEmail()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Account not read (${e.javaClass.simpleName})")
            null
        }
        if (email != null && settings.currentDriveEnabled()) settings.setDriveAccount(email)
    }

    suspend fun devices(): List<DriveDevice> = channel.devices()

    suspend fun removeDevice(fileId: String) = channel.removeDevice(fileId)

    internal companion object {
        private const val TAG = "DriveConnection"
        const val ACCOUNT_RETRY_MS = 60 * 60_000L
    }
}
