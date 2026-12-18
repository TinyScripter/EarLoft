package de.kleinabersmart.earloft.core.data.pairing

import android.util.Log
import de.kleinabersmart.earloft.core.data.devicesync.DriveChannel
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Carries the sealed pairing package through the hidden Google Drive folder (concept 18.4a): the phone uploads it as
 * `pairing-<id>`, the car picks it up and deletes it. Both need the Drive sync turned on with the same Google account.
 */
@Singleton
class PairingTransfer @Inject constructor(private val drive: DriveChannel) {

    /** Whether the Drive sync is on here. */
    suspend fun driveReady(): Boolean = drive.isConnected()

    /** The Google account the Drive data is in; `null` if Drive doesn't tell it. */
    suspend fun accountEmail(): String? = drive.accountEmail()

    // --- Phone ---

    /** Uploads [sealed] for [code]; returns the file's ID for [pickedUp]. */
    suspend fun upload(code: PairingCode, sealed: ByteArray): String {
        removeStale()
        return drive.createFile(fileName(code.idText), sealed).id
    }

    /** Whether the car has taken the file (it deletes it after the import). */
    suspend fun pickedUp(fileId: String): Boolean = drive.filesStartingWith(PREFIX).none { it.id == fileId }

    /** The car didn't come for it: the file must not stay in Drive. */
    suspend fun withdraw(fileId: String) = drive.deleteFile(fileId)

    // --- Car ---

    /** The package for [code], once the phone has uploaded it: its file ID and contents. */
    suspend fun fetch(code: PairingCode): Pair<String, ByteArray>? {
        val name = fileName(code.idText)
        val file = drive.filesStartingWith(PREFIX).firstOrNull { it.name == name } ?: return null
        return file.id to drive.downloadFile(file.id)
    }

    /** Removes the picked-up (or unreadable) package. */
    suspend fun remove(fileId: String) = drive.deleteFile(fileId)

    /** Packages nobody came for (page closed, phone gave up offline) are removed after an hour. */
    suspend fun removeStale() {
        val cutoff = drive.now() - STALE_MS
        drive.filesStartingWith(PREFIX).filter { it.modifiedAtMs in 1 until cutoff }.forEach {
            Log.i(TAG, "Removing a pairing package nobody picked up")
            drive.deleteFile(it.id)
        }
    }

    private companion object {
        const val TAG = "PairingTransfer"
        const val PREFIX = "pairing-"
        const val STALE_MS = 60 * 60_000L

        fun fileName(id: String) = "$PREFIX$id"
    }
}
