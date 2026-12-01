package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import android.os.Build
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * This installation in the device sync (`sync_konzept.md` 4.2): a random ID, created once, in `noBackupFilesDir`. A restored
 * installation gets a new one; otherwise it would write on as the old device.
 */
@Singleton
class DeviceIdentity internal constructor(
    @param:ApplicationContext private val context: Context,
    /** Tests: two devices in one process. */
    private val fixedId: String?,
    /** Tests: the name instead of the system's. */
    private val fixedName: (() -> String)? = null,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, null)

    val deviceId: String by lazy {
        fixedId ?: File(context.noBackupFilesDir, FILE).let { file ->
            file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.matches(ID_PATTERN) }
                ?: UUID.randomUUID().toString().replace("-", "").also { file.writeText(it) }
        }
    }

    /**
     * Shown to the user as the name of this device: the one in the system settings ("About phone" → "Device name"; the model unless
     * the user renamed it), otherwise manufacturer and model. Read each time: the user may rename the device.
     */
    val deviceName: String
        get() = fixedName?.invoke()
            ?: Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.trim()?.takeIf { it.isNotEmpty() }
            ?: listOf(Build.MANUFACTURER, Build.MODEL).filterNot { it.isNullOrBlank() }
                .joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
                .ifBlank { "Android" }

    companion object {
        private const val FILE = "device_sync_id"
        private val ID_PATTERN = Regex("[0-9a-f]{32}")
    }
}
