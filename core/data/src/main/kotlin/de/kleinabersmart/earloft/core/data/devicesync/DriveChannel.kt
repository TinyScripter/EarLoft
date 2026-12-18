package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.devicesync.SyncFiles.toRecords
import de.kleinabersmart.earloft.core.database.dao.DeviceSyncDao
import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.drive.DriveApi
import de.kleinabersmart.earloft.core.network.drive.DriveFile
import kotlinx.serialization.Serializable
import java.io.IOException
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Access to Google Drive (`sync_konzept.md` 4.1). The Google implementation lives in `:app` (it needs Play services and, for the
 * consent, an activity).
 */
interface DriveAuth {
    /** A valid access token, without asking the user; `null` if Google needs the user's consent (again). */
    suspend fun token(): String?

    /** [token] was rejected (expired, access revoked); the next [token] fetches a new one. */
    suspend fun clearToken(token: String)
}

/** The phone app binds [DriveAuth], the watch doesn't (it has no Drive sync). */
@Module
@InstallIn(SingletonComponent::class)
internal interface OptionalDriveAuthModule {
    @BindsOptionalOf
    fun driveAuth(): DriveAuth
}

/** Google needs the user's consent again; the sync shows it and waits. */
class DriveAuthRequiredException : IOException("Google Drive authorization needed")

/** A device that syncs via Google Drive: its file there. */
data class DriveDevice(val fileId: String, val name: String, val writtenAt: Long, val isThis: Boolean)

/** The resume state of [DriveChannel]. */
@Serializable
internal data class DriveState(
    /** This device's file. */
    val fileId: String? = null,
    /** [SyncFiles.hash] of what was last written. */
    val writtenHash: String? = null,
    /** The device name in the file's properties (it changes when the user renames the device). */
    val writtenName: String? = null,
    /** The checksum of every other file as last read: unchanged ones aren't downloaded again. */
    val seen: Map<String, String> = emptyMap(),
)

/**
 * The Google Drive channel (`sync_konzept.md` 4): carries every kind. Each device writes one file with everything it knows into the
 * app's hidden folder and reads the files of the others; there are no write conflicts, and a new device finds everything in any file.
 */
@Singleton
class DriveChannel(
    private val api: DriveApi,
    /** `null` in an app without Google Drive access (the watch). */
    private val auth: DriveAuth?,
    private val settings: DeviceSyncSettings,
    private val identity: DeviceIdentity,
    private val dao: DeviceSyncDao,
    private val clock: ClockOffset,
) : SyncChannel {

    @Inject
    constructor(
        api: DriveApi,
        auth: Optional<DriveAuth>,
        settings: DeviceSyncSettings,
        identity: DeviceIdentity,
        dao: DeviceSyncDao,
        clock: ClockOffset,
    ) : this(api, auth.orElse(null), settings, identity, dao, clock)

    override val id: String = ID

    override val carriesWholeLedger: Boolean get() = true

    override suspend fun isConnected(): Boolean = auth != null && settings.currentDriveEnabled()

    private val ownName: String get() = fileName(identity.deviceId)

    override suspend fun push(records: List<SyncRecordEntity>, state: String, firstSync: Boolean): String {
        var current = decodeState(state)
        // The file holds everything this device knows, not only what changed.
        val all = SyncFiles.of(dao.records())
        val hash = SyncFiles.hash(all)
        val name = identity.deviceName.take(MAX_NAME)
        val fileId = current.fileId
        if (fileId != null && hash == current.writtenHash) {
            if (name == current.writtenName) return encodeState(current)
            // Only renamed: the list of devices should show the new name.
            withToken { token -> api.updateProperties(token, fileId, mapOf(PROP_NAME to name), clock::sample) }
            return encodeState(current.copy(writtenName = name))
        }
        val contents = SyncFiles.encode(SyncFile(deviceId = identity.deviceId, deviceName = identity.deviceName, writtenAt = clock.now(), records = all))
        val file = withToken { token ->
            val existing = current.fileId ?: api.list(token, clock::sample).firstOrNull { it.name == ownName }?.id
            val updated = existing?.let {
                try {
                    api.update(token, it, contents, clock::sample)
                } catch (e: HttpStatusException) {
                    // Deleted meanwhile (by the user in Drive, or "Remove device" on another device): write it anew.
                    if (e.status != 404) throw e
                    null
                }
            }
            // An existing file (also one kept after "Turn off") may still carry an old device name.
            if (updated != null && current.writtenName != name) api.updateProperties(token, updated.id, mapOf(PROP_NAME to name), clock::sample)
            updated ?: create(token, contents)
        }
        current = current.copy(fileId = file.id, writtenHash = hash, writtenName = name)
        Log.i(TAG, "Wrote ${all.size} records")
        return encodeState(current)
    }

    private suspend fun create(token: String, contents: ByteArray): DriveFile = api.create(
        token, ownName, mapOf(PROP_FORMAT to SyncFile.FORMAT.toString(), PROP_DEVICE to identity.deviceId, PROP_NAME to identity.deviceName.take(MAX_NAME)),
        contents, clock::sample,
    )

    override suspend fun pull(state: String, firstSync: Boolean): ChannelPull {
        val current = decodeState(state)
        val records = ArrayList<SyncRecord>()
        val seen = HashMap<String, String>()
        withToken { token ->
            val cutoff = clock.now() - STALE_DEVICE_MS
            for (file in api.list(token, clock::sample)) {
                if (file.name == ownName || !file.name.startsWith(PREFIX)) continue
                if (file.modifiedAtMs in 1 until cutoff) {
                    Log.i(TAG, "Removing the file of a device not seen for half a year")
                    api.delete(token, file.id, clock::sample)
                    continue
                }
                val checksum = file.md5Checksum.orEmpty()
                if (checksum.isNotEmpty() && current.seen[file.id] == checksum) {
                    seen[file.id] = checksum
                    continue
                }
                try {
                    records += SyncFiles.decode(api.download(token, file.id, clock::sample)).toRecords()
                    seen[file.id] = checksum
                } catch (e: NewerSyncFileException) {
                    // Another device runs a newer version; it will understand this one's file. Its own waits for an update here.
                    Log.w(TAG, "Skipped a file of a newer version (${e.message})")
                }
            }
        }
        return ChannelPull(records, encodeState(current.copy(seen = seen)))
    }

    /** The devices with a file in Drive, this one first; two devices of the same name are told apart by the start of their ID. */
    suspend fun devices(): List<DriveDevice> = withToken { token ->
        val files = api.list(token, clock::sample).filter { it.name.startsWith(PREFIX) }
        val nameOf = files.associateWith { it.appProperties[PROP_NAME].orEmpty().ifEmpty { it.name } }
        val counts = nameOf.values.groupingBy { it }.eachCount()
        files.map { file ->
            val name = nameOf.getValue(file)
            val id = file.appProperties[PROP_DEVICE] ?: file.name.removePrefix(PREFIX)
            val shown = if (counts.getValue(name) > 1) "$name (${id.take(SHORT_ID)})" else name
            DriveDevice(file.id, shown, file.modifiedAtMs, file.name == ownName)
        }.sortedWith(compareByDescending<DriveDevice> { it.isThis }.thenByDescending { it.writtenAt })
    }

    /** The e-mail address of the Google account the data is in; `null` if Drive doesn't tell it. */
    suspend fun accountEmail(): String? = withToken { token -> api.accountEmail(token, clock::sample) }

    /** Removes the file of a device (it writes a new one the next time it syncs). */
    suspend fun removeDevice(fileId: String) = withToken { token -> api.delete(token, fileId, clock::sample) }

    /** Deletes this device's file. */
    suspend fun deleteOwnFile() = withToken { token ->
        api.list(token, clock::sample).filter { it.name == ownName }.forEach { api.delete(token, it.id, clock::sample) }
    }

    /** Deletes the files of all devices. */
    suspend fun deleteAll() = withToken { token ->
        api.list(token, clock::sample).forEach { api.delete(token, it.id, clock::sample) }
    }

    // --- Files of other features in the app folder (car pairing, concept 18.4a); the sync ignores them (not `device-…`). ---

    internal suspend fun filesStartingWith(prefix: String): List<DriveFile> =
        withToken { token -> api.list(token, clock::sample).filter { it.name.startsWith(prefix) } }

    internal suspend fun createFile(name: String, contents: ByteArray): DriveFile =
        withToken { token -> api.create(token, name, emptyMap(), contents, clock::sample) }

    internal suspend fun downloadFile(fileId: String): ByteArray = withToken { token -> api.download(token, fileId, clock::sample) }

    /** Deletes a file; one that is already gone counts as deleted. */
    internal suspend fun deleteFile(fileId: String) = withToken { token ->
        try {
            api.delete(token, fileId, clock::sample)
        } catch (e: HttpStatusException) {
            if (e.status != 404) throw e
        }
    }

    /** Server time estimate, for the age of files. */
    internal fun now(): Long = clock.now()

    /** Runs [block] with a token; one rejected token is replaced once. */
    private suspend fun <T> withToken(block: suspend (String) -> T): T {
        val auth = auth ?: throw DriveAuthRequiredException()
        val token = auth.token() ?: throw DriveAuthRequiredException()
        return try {
            block(token)
        } catch (e: HttpStatusException) {
            if (!e.isAuthError) throw e
            auth.clearToken(token)
            block(auth.token() ?: throw DriveAuthRequiredException())
        }
    }

    private fun decodeState(text: String): DriveState = DriveState.serializer().decodeOrNull(text.ifEmpty { null }) ?: DriveState()

    private fun encodeState(state: DriveState): String = DriveState.serializer().encode(state)

    companion object {
        const val ID = "drive"
        private const val PREFIX = "device-"
        private const val PROP_FORMAT = "format"
        private const val PROP_DEVICE = "deviceId"
        private const val PROP_NAME = "deviceName"
        private const val MAX_NAME = 60
        private const val SHORT_ID = 4

        /** Files not written for this long belong to devices that are gone (`sync_konzept.md` 4.3). */
        const val STALE_DEVICE_MS = 180L * 24 * 60 * 60_000
        private const val TAG = "DriveChannel"

        fun fileName(deviceId: String) = "$PREFIX$deviceId.json.gz"
    }
}
