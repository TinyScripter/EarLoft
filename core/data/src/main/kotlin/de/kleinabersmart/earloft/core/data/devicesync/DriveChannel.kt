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
    /** When that was (server time); 0 in the state of a version before the months of music. */
    val writtenAt: Long = 0,
    /** The checksum of every other file and every month of music as last read or written: unchanged ones aren't downloaded again. */
    val seen: Map<String, String> = emptyMap(),
    /** The months of music in Drive by file name, as last read or written. */
    val music: Map<String, MusicFile> = emptyMap(),
    /** Second files of the same month (two devices created it at the same time), read already: to be deleted. */
    val extraMusic: List<String> = emptyList(),
)

/**
 * A month of music in Drive. [hash]: of the payload in it ([SyncFiles.hash]), empty if it holds none that can be read; `null` for a
 * file of a newer version, which this one leaves alone.
 */
@Serializable
internal data class MusicFile(val id: String, val hash: String?)

/**
 * The Google Drive channel (`sync_konzept.md` 4): carries every kind. Each device writes one file with everything it knows into the
 * app's hidden folder and reads the files of the others; there are no write conflicts, and a new device finds everything in any file.
 *
 * The music listening history ([SyncKind.MUSIC_PLAYS]) only ever grows, so it has files of its own, one per device and month: a play
 * then costs the current month, not the history of all devices. Every device reads them, and writes a month whose file is missing or
 * doesn't say what it knows; as a rule that is only the device that played. Such a file may be written by two devices at once. What
 * one of them overwrites comes back: the other one finds its file changed, adds up both ([SyncApplier.adopt]) and writes the sum.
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
        // Before 1.1.1 the music in the files of others was skipped, but they counted as seen: read them once more. A device that is
        // gone never writes its file again.
        if (current.writtenAt == 0L) current = current.copy(seen = emptyMap())
        // The file holds everything this device knows, not only what changed; the music has files of its own ([afterApply]).
        val all = SyncFiles.of(dao.records().filter { it.kind != SyncKind.MUSIC_PLAYS.name })
        val hash = SyncFiles.hash(all)
        val name = identity.deviceName.take(MAX_NAME)
        val fileId = current.fileId
        // Now and then also unchanged: a device that only plays music would otherwise count as gone ([STALE_DEVICE_MS]).
        if (fileId != null && hash == current.writtenHash && clock.now() - current.writtenAt < REWRITE_MS) {
            if (name == current.writtenName) return encodeState(current)
            // Only renamed: the list of devices should show the new name.
            withToken { token -> api.updateProperties(token, fileId, mapOf(PROP_NAME to name), clock::sample) }
            return encodeState(current.copy(writtenName = name))
        }
        val writtenAt = clock.now()
        val contents = SyncFiles.encode(SyncFile(deviceId = identity.deviceId, deviceName = identity.deviceName, writtenAt = writtenAt, records = all))
        val file = withToken { token ->
            val existing = current.fileId ?: api.list(token, clock::sample).firstOrNull { it.name == ownName }?.id
            val updated = existing?.let { updateIfThere(token, it, contents) }
            // An existing file (also one kept after "Turn off") may still carry an old device name.
            if (updated != null && current.writtenName != name) api.updateProperties(token, updated.id, mapOf(PROP_NAME to name), clock::sample)
            updated ?: create(token, contents)
        }
        current = current.copy(fileId = file.id, writtenHash = hash, writtenName = name, writtenAt = writtenAt)
        Log.i(TAG, "Wrote ${all.size} records")
        return encodeState(current)
    }

    /** `null` if the file was deleted meanwhile (by the user in Drive, or "Remove device" on another device): write it anew. */
    private suspend fun updateIfThere(token: String, fileId: String, contents: ByteArray): DriveFile? = try {
        api.update(token, fileId, contents, clock::sample)
    } catch (e: HttpStatusException) {
        if (e.status != 404) throw e
        null
    }

    private suspend fun create(token: String, contents: ByteArray): DriveFile = api.create(
        token, ownName, mapOf(PROP_FORMAT to SyncFile.FORMAT.toString(), PROP_DEVICE to identity.deviceId, PROP_NAME to identity.deviceName.take(MAX_NAME)),
        contents, clock::sample,
    )

    override suspend fun pull(state: String, firstSync: Boolean): ChannelPull {
        val current = decodeState(state)
        return withToken { token ->
            val records = ArrayList<SyncRecord>()
            val seen = HashMap<String, String>()
            val cutoff = clock.now() - STALE_DEVICE_MS
            val files = api.list(token, clock::sample)
            for (file in files) {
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
            val months = pullMusic(token, files.filter { it.name.startsWith(MUSIC_PREFIX) }, current, records, seen)
            ChannelPull(records, encodeState(months.copy(seen = seen)))
        }
    }

    /**
     * Reads the months of music that changed, also those of this device (another one may have added plays). They have no age limit:
     * a month that is over is never written again. @return [current] with what is in Drive now.
     */
    private suspend fun pullMusic(
        token: String,
        files: List<DriveFile>,
        current: DriveState,
        records: MutableList<SyncRecord>,
        seen: MutableMap<String, String>,
    ): DriveState {
        val music = HashMap<String, MusicFile>()
        val extra = ArrayList<String>()
        // By ID: of two files of the same month every device keeps the same one.
        for (file in files.sortedBy { it.id }) {
            val isExtra = file.name in music
            val checksum = file.md5Checksum.orEmpty()
            val known = current.music[file.name]?.takeIf { it.id == file.id }
            if (!isExtra && known != null && checksum.isNotEmpty() && current.seen[file.id] == checksum) {
                music[file.name] = known
                seen[file.id] = checksum
                continue
            }
            val contents = api.download(token, file.id, clock::sample)
            val month = try {
                SyncFiles.decode(contents).toRecords().firstOrNull { it.kind == SyncKind.MUSIC_PLAYS && musicFileName(it.key) == file.name }
            } catch (e: NewerSyncFileException) {
                Log.w(TAG, "Skipped a month of a newer version (${e.message})")
                // Not remembered as seen: after an update of the app it can be read.
                if (!isExtra) music[file.name] = MusicFile(file.id, hash = null)
                continue
            } catch (e: IOException) {
                // Damaged: a device that knows the month writes it anew.
                Log.w(TAG, "A month of music is not readable", e)
                null
            }
            if (month != null) records += month
            if (isExtra) {
                extra += file.id
            } else {
                music[file.name] = MusicFile(file.id, month?.payload?.let(SyncFiles::hash).orEmpty())
                seen[file.id] = checksum
            }
        }
        return current.copy(music = music, extraMusic = extra)
    }

    /**
     * Writes the months of music whose file is missing or says something else than the ledger. Only now, not with [push]: the ledger
     * has just taken in what is in Drive, so nothing unread is overwritten.
     */
    override suspend fun afterApply(state: String): ChannelPull {
        var current = decodeState(state)
        var written = 0
        for (record in dao.recordsOf(SyncKind.MUSIC_PLAYS.name)) {
            val payload = record.payload
            if (record.deleted || payload == null) continue
            val name = musicFileName(record.key) ?: continue
            val known = current.music[name]
            if (known != null && known.hash == null) continue
            // Only the plays count: the same ones recorded by two devices at different times would go back and forth for ever.
            val hash = SyncFiles.hash(payload)
            if (known?.hash == hash) continue
            val contents = SyncFiles.encode(SyncFile(deviceId = identity.deviceId, writtenAt = clock.now(), records = SyncFiles.of(listOf(record))))
            val file = withToken { token ->
                known?.let { updateIfThere(token, it.id, contents) }
                    ?: api.create(token, name, mapOf(PROP_FORMAT to SyncFile.FORMAT.toString()), contents, clock::sample)
            }
            current = current.copy(music = current.music + (name to MusicFile(file.id, hash)), seen = current.seen + (file.id to file.md5Checksum.orEmpty()))
            written++
        }
        // Their plays are in the ledger, and so by now in the file that stays.
        for (fileId in current.extraMusic) deleteFile(fileId)
        if (written > 0) Log.i(TAG, "Wrote $written months of music")
        return ChannelPull(emptyList(), encodeState(current.copy(extraMusic = emptyList())))
    }

    /** The devices with a file in Drive, this one first; two devices of the same name are told apart by the start of their ID. */
    suspend fun devices(): List<DriveDevice> = withToken { token ->
        val (files, others) = api.list(token, clock::sample).partition { it.name.startsWith(PREFIX) }
        val nameOf = files.associateWith { it.appProperties[PROP_NAME].orEmpty().ifEmpty { it.name } }
        val counts = nameOf.values.groupingBy { it }.eachCount()
        files.map { file ->
            val name = nameOf.getValue(file)
            val id = file.appProperties[PROP_DEVICE] ?: file.name.removePrefix(PREFIX)
            val shown = if (counts.getValue(name) > 1) "$name (${id.take(SHORT_ID)})" else name
            // A device that only played music since wrote only a month of it.
            val musicAt = others.filter { it.name.startsWith(musicPrefix(id)) }.maxOfOrNull { it.modifiedAtMs } ?: 0
            DriveDevice(file.id, shown, maxOf(file.modifiedAtMs, musicAt), file.name == ownName)
        }.sortedWith(compareByDescending<DriveDevice> { it.isThis }.thenByDescending { it.writtenAt })
    }

    /** The e-mail address of the Google account the data is in; `null` if Drive doesn't tell it. */
    suspend fun accountEmail(): String? = withToken { token -> api.accountEmail(token, clock::sample) }

    /** Removes the file of a device (it writes a new one the next time it syncs). The music played on it stays part of the history. */
    suspend fun removeDevice(fileId: String) = withToken { token -> api.delete(token, fileId, clock::sample) }

    /**
     * Deletes this device's file and its months of music; those of devices that are gone as well if no other device is left. Other
     * devices write the months they know again, as their files always carried what they knew.
     */
    suspend fun deleteOwnFile() = withToken { token ->
        val files = api.list(token, clock::sample)
        val alone = files.none { it.name.startsWith(PREFIX) && it.name != ownName }
        val music = if (alone) MUSIC_PREFIX else musicPrefix(identity.deviceId)
        files.filter { it.name == ownName || it.name.startsWith(music) }.forEach { api.delete(token, it.id, clock::sample) }
    }

    /** Deletes the files of all devices. */
    suspend fun deleteAll() = withToken { token ->
        api.list(token, clock::sample).forEach { api.delete(token, it.id, clock::sample) }
    }

    // --- Files of other features in the app folder (car pairing, concept 18.4a); the sync ignores them (not `device-…` or `music-…`). ---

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
        private const val MUSIC_PREFIX = "music-"
        private const val SUFFIX = ".json.gz"
        private const val PROP_FORMAT = "format"
        private const val PROP_DEVICE = "deviceId"
        private const val PROP_NAME = "deviceName"
        private const val MAX_NAME = 60
        private const val SHORT_ID = 4

        /** Files not written for this long belong to devices that are gone (`sync_konzept.md` 4.3). */
        const val STALE_DEVICE_MS = 180L * 24 * 60 * 60_000

        /** The own file is written again after this even if nothing in it changed. */
        const val REWRITE_MS = 30L * 24 * 60 * 60_000
        private const val TAG = "DriveChannel"

        fun fileName(deviceId: String) = "$PREFIX$deviceId$SUFFIX"

        private fun musicPrefix(deviceId: String) = "$MUSIC_PREFIX$deviceId-"

        /** The file of a [SyncKeys.musicPlays] record; `null` if the key is malformed. */
        fun musicFileName(key: String): String? {
            val (deviceId, month) = SyncKeys.splitListening(key) ?: return null
            return if (MusicPlays.rangeOf(month) == null) null else "${musicPrefix(deviceId)}$month$SUFFIX"
        }
    }
}
