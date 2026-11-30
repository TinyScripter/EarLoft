package de.kleinabersmart.earloft.core.data.devicesync

import javax.inject.Inject
import javax.inject.Singleton

/** Turning the sync via Google Drive on and off (`sync_konzept.md` 4.1, 4.3). The consent itself is asked for by the UI. */
@Singleton
class DriveConnection @Inject constructor(
    private val settings: DeviceSyncSettings,
    private val engine: SyncEngine,
    private val channel: DriveChannel,
) {
    /** After the user agreed: the next exchange is a first one (nothing is removed on either side). */
    suspend fun enable() {
        engine.forget(channel)
        settings.setDriveEnabled(true)
    }

    /** Turns it off; with [deleteOwnFile] this device's file goes as well (the others keep theirs). */
    suspend fun disable(deleteOwnFile: Boolean) {
        if (deleteOwnFile) channel.deleteOwnFile()
        settings.setDriveEnabled(false)
        engine.forget(channel)
    }

    /** Deletes the files of all devices and turns it off here; the others write theirs anew while they stay on. */
    suspend fun deleteAll() {
        channel.deleteAll()
        settings.setDriveEnabled(false)
        engine.forget(channel)
    }

    suspend fun devices(): List<DriveDevice> = channel.devices()

    suspend fun removeDevice(fileId: String) = channel.removeDevice(fileId)
}
