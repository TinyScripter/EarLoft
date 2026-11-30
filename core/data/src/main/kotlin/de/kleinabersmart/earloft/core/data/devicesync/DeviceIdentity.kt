package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * This installation in the device sync (`ideas/sync_konzept.md` 4.2): a random ID, created once, in `noBackupFilesDir`. A restored
 * installation gets a new one; otherwise it would write on as the old device.
 */
@Singleton
class DeviceIdentity @Inject constructor(@param:ApplicationContext private val context: Context) {

    val deviceId: String by lazy {
        val file = File(context.noBackupFilesDir, FILE)
        file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.matches(ID_PATTERN) }
            ?: UUID.randomUUID().toString().replace("-", "").also { file.writeText(it) }
    }

    /** Shown to the user as the name of this device: manufacturer and model. */
    val deviceName: String
        get() = listOf(Build.MANUFACTURER, Build.MODEL).filterNot { it.isNullOrBlank() }
            .joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
            .ifBlank { "Android" }

    companion object {
        private const val FILE = "device_sync_id"
        private val ID_PATTERN = Regex("[0-9a-f]{32}")
    }
}
