package de.kleinabersmart.earloft.wear.download

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import javax.inject.Inject
import javax.inject.Singleton

/** Running download of file [trackIndex] of episode or book [bookId]; [total] is `null` while the size is unknown. */
data class SpokenFileProgress(val bookId: Long, val trackIndex: Int, val done: Long, val total: Long?)

/** The last download error; [title] and [at] (Unix ms) are missing if it isn't about a single title or comes from an older version. */
data class WatchError(val error: WearDownloadError, val title: String? = null, val at: Long? = null)

/**
 * What the watch remembers without it belonging in the library: the settings from the phone
 * (`/earloft/settings`, Wear concept 4) and the messages for the status report.
 */
@Singleton
class WatchState @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences("watch_state", Context.MODE_PRIVATE)

    /** Failed attempts at loading from the server per `sourceUid`; after [SERVER_ATTEMPTS] it goes via the phone (Wear concept 8.3). */
    private val serverFailures = context.getSharedPreferences("watch_server_failures", Context.MODE_PRIVATE)

    /**
     * Covers that could not be fetched (none on the server, or not reachable), with the time of the attempt. Such an album
     * doesn't start the download job again for [COVER_RETRY_MS] (review G48); the job still tries it whenever it runs anyway.
     */
    private val coverMisses = context.getSharedPreferences("watch_cover_misses", Context.MODE_PRIVATE)

    /**
     * Real sizes of episode and book files that did not fit (review H4), as the server reported them. The planner counts
     * them instead of its estimate from the duration: otherwise it would queue such a file again and again as soon as there
     * is some room, and every run would end with "storage full".
     */
    private val fileSizes = context.getSharedPreferences("watch_file_sizes", Context.MODE_PRIVATE)

    fun recordFileSize(bookId: Long, trackIndex: Int, bytes: Long) {
        fileSizes.edit { putLong(fileSizeKey(bookId, trackIndex), bytes) }
    }

    /** The size noted by [recordFileSize]; `null` if the file never ran out of room. */
    fun fileSize(bookId: Long, trackIndex: Int): Long? =
        fileSizes.getLong(fileSizeKey(bookId, trackIndex), -1).takeIf { it > 0 }

    fun clearFileSize(bookId: Long, trackIndex: Int) {
        val key = fileSizeKey(bookId, trackIndex)
        if (fileSizes.contains(key)) fileSizes.edit { remove(key) }
    }

    private fun fileSizeKey(bookId: Long, trackIndex: Int) = "$bookId:$trackIndex"

    /** Like [recordFileSize] for the original of a song from the phone (review3 Q33). */
    fun recordSongSize(uid: String, bytes: Long) {
        fileSizes.edit { putLong(songSizeKey(uid), bytes) }
    }

    /** The size noted by [recordSongSize]; `null` if the song never ran out of room. */
    fun songSize(uid: String): Long? = fileSizes.getLong(songSizeKey(uid), -1).takeIf { it > 0 }

    fun clearSongSize(uid: String) {
        val key = songSizeKey(uid)
        if (fileSizes.contains(key)) fileSizes.edit { remove(key) }
    }

    private fun songSizeKey(uid: String) = "song:$uid"

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<WearSettingsDto> = _settings.asStateFlow()

    private val _missingForStorage = MutableStateFlow(prefs.getInt(KEY_MISSING, 0))

    /** Tracks not queued because of the storage limit (Wear concept 8.1). */
    val missingForStorage: StateFlow<Int> = _missingForStorage.asStateFlow()

    /** Stored as a code, not as text: the phone shows it in its own language (review2 Z20). A text of an older version is dropped. */
    // The full storage of an older version (`last_error_storage_full`) still counts: it is a state, and a waiting
    // `StorageRoomWorker` would otherwise end without planning (review3 Q29).
    private val _lastErrorInfo = MutableStateFlow(
        (
            WearDownloadError.of(prefs.getString(KEY_LAST_ERROR_CODE, null))
                ?: WearDownloadError.STORAGE_FULL.takeIf { prefs.getBoolean(KEY_LAST_ERROR_STORAGE_FULL, false) }
            )?.let { WatchError(it, prefs.getString(KEY_LAST_ERROR_TITLE, null), prefs.getLong(KEY_LAST_ERROR_AT, 0).takeIf { at -> at > 0 }) },
    )

    /** [lastError] with the title it was about and when it happened (E15). */
    val lastErrorInfo: StateFlow<WatchError?> = _lastErrorInfo.asStateFlow()

    private val _lastError = MutableStateFlow(_lastErrorInfo.value?.error)
    val lastError: StateFlow<WearDownloadError?> = _lastError.asStateFlow()

    private val _loadNow = MutableStateFlow(prefs.getBoolean(KEY_LOAD_NOW, false))

    /** "Load now" ([WearDownloadScheduler.loadNow]): what is waiting doesn't wait for the charger, whatever the phone's setting says. */
    val loadNow: StateFlow<Boolean> = _loadNow.asStateFlow()

    fun setLoadNow(loadNow: Boolean) {
        if (loadNow == _loadNow.value) return
        prefs.edit { putBoolean(KEY_LOAD_NOW, loadNow) }
        _loadNow.value = loadNow
    }

    private val _explainedPermissions = MutableStateFlow(prefs.getStringSet(KEY_EXPLAINED_PERMISSIONS, null).orEmpty().toSet())

    /**
     * Runtime permissions the start screen has already explained and asked for (W3): it asks for each once, at the first
     * opening where it is needed. Afterwards only the hints remain (home network on the start and storage screens).
     */
    val explainedPermissions: StateFlow<Set<String>> = _explainedPermissions.asStateFlow()

    fun markPermissionsExplained(permissions: Collection<String>) {
        val explained = _explainedPermissions.value + permissions
        prefs.edit { putStringSet(KEY_EXPLAINED_PERMISSIONS, explained) }
        _explainedPermissions.value = explained
    }

    private val _waitingForWifi = MutableStateFlow(prefs.getBoolean(KEY_WAITING_WIFI, false))

    /** The last run got no Wi-Fi (off or out of range); the downloads wait for the next attempt. */
    val waitingForWifi: StateFlow<Boolean> = _waitingForWifi.asStateFlow()

    private val _spokenFileProgress = MutableStateFlow<SpokenFileProgress?>(null)

    /**
     * The file of an episode or book currently downloading (in memory only: unlike for songs, the progress is not stored in
     * the database); `null` if none is downloading.
     */
    val spokenFileProgress: StateFlow<SpokenFileProgress?> = _spokenFileProgress.asStateFlow()

    fun setSpokenFileProgress(progress: SpokenFileProgress?) {
        _spokenFileProgress.value = progress
    }

    /** Server and manifest from the phone that were last fully applied (see `PhoneLibrarySync`). */
    var appliedPhoneStamp: String?
        get() = prefs.getString(KEY_APPLIED_STAMP, null)
        set(value) = prefs.edit { putString(KEY_APPLIED_STAMP, value) }

    /**
     * Quality or the charger rule changed: the running download starts over with the next plan. Kept until that plan ran, also across
     * a failed sync or the end of the process; the settings themselves are saved at once and would show no change any more
     * (review5 P66).
     */
    var downloadRestartPending: Boolean
        get() = prefs.getBoolean(KEY_RESTART_PENDING, false)
        set(value) = prefs.edit { putBoolean(KEY_RESTART_PENDING, value) }

    /** @return `true` if something changed. */
    fun updateSettings(settings: WearSettingsDto): Boolean {
        if (settings == _settings.value) return false
        prefs.edit { putString(KEY_SETTINGS, WearCodec.encode(settings).decodeToString()) }
        _settings.value = settings
        return true
    }

    /** Counts a failed attempt at loading from the server. @return the count so far. */
    fun recordServerFailure(sourceUid: String): Int {
        val count = serverFailures.getInt(sourceUid, 0) + 1
        serverFailures.edit { putInt(sourceUid, count) }
        return count
    }

    /** Counts a failed attempt for several songs at once (the server was unreachable, not just one song). */
    fun recordServerFailures(sourceUids: Collection<String>) {
        if (sourceUids.isEmpty()) return
        serverFailures.edit { sourceUids.forEach { putInt(it, serverFailures.getInt(it, 0) + 1) } }
    }

    fun hasServerFailedTooOften(sourceUid: String): Boolean = serverFailures.getInt(sourceUid, 0) >= SERVER_ATTEMPTS

    /**
     * Notes whether the last failed attempt for these keys was a login or access the server refused. Kept with the failed
     * attempts, so a song or book that goes to the phone later (other songs of the same server, or a later run after the phone
     * was away) still tells the login if the phone has no copy either (A3).
     */
    fun setServerDenied(keys: Collection<String>, denied: Boolean) {
        if (keys.isEmpty()) return
        serverFailures.edit { keys.forEach { if (denied) putBoolean(DENIED_PREFIX + it, true) else remove(DENIED_PREFIX + it) } }
    }

    fun wasServerDenied(key: String): Boolean = serverFailures.getBoolean(DENIED_PREFIX + key, false)

    /**
     * Notes that these songs now come via the phone although the server does not count any failed attempts (yet), e.g. because
     * the watch does not know the source. Only for displaying the remaining time; the server is still asked first.
     */
    fun markViaPhone(sourceUids: Collection<String>) {
        if (sourceUids.isEmpty()) return
        serverFailures.edit { sourceUids.forEach { putBoolean(VIA_PHONE_PREFIX + it, true) } }
    }

    fun isMarkedViaPhone(sourceUid: String): Boolean = serverFailures.getBoolean(VIA_PHONE_PREFIX + sourceUid, false)

    fun clearServerFailures(sourceUid: String) {
        val viaPhoneKey = VIA_PHONE_PREFIX + sourceUid
        val deniedKey = DENIED_PREFIX + sourceUid
        if (serverFailures.contains(sourceUid) || serverFailures.contains(viaPhoneKey) || serverFailures.contains(deniedKey)) {
            serverFailures.edit { remove(sourceUid).remove(viaPhoneKey).remove(deniedKey) }
        }
    }

    /**
     * A file of an episode or book came over the phone. Progress: the next retry starts from the short interval again. The
     * server failures of [failureKey] stay while [moreToCome] files of it are still waiting, so the rest of a book follows
     * over the phone in the same run instead of three server attempts per file with a growing interval (review2 J6); they go
     * once it is complete or the server delivers a file again.
     */
    fun deliveredViaPhone(failureKey: String, moreToCome: Boolean) {
        clearRetries()
        if (!moreToCome) clearServerFailures(failureKey)
    }

    /** For "Retry": otherwise every song would go straight to the phone without asking the server again. */
    fun clearAllServerFailures() {
        serverFailures.edit { clear() }
    }

    fun setMissingForStorage(count: Int) {
        prefs.edit { putInt(KEY_MISSING, count) }
        _missingForStorage.value = count
    }

    /** [title]: the song, episode or book it happened with; `null` if it isn't about a single one. */
    fun setLastError(error: WearDownloadError?, title: String? = null, now: Long = System.currentTimeMillis()) {
        prefs.edit {
            putString(KEY_LAST_ERROR_CODE, error?.name)
            putString(KEY_LAST_ERROR_TITLE, title.takeIf { error != null })
            if (error != null) putLong(KEY_LAST_ERROR_AT, now) else remove(KEY_LAST_ERROR_AT)
            remove(KEY_LAST_ERROR)
            remove(KEY_LAST_ERROR_STORAGE_FULL)
        }
        _lastErrorInfo.value = error?.let { WatchError(it, title, now) }
        _lastError.value = error
    }

    /**
     * The storage ran full during a transfer. Unlike the other errors this describes a state: [clearStorageFullError] removes it
     * as soon as there is room again, otherwise the phone kept showing it after space was freed.
     */
    fun setStorageFullError(title: String? = null) = setLastError(WearDownloadError.STORAGE_FULL, title)

    /** The last error is the full storage ([setStorageFullError]). */
    val isStorageFull: Boolean get() = _lastError.value == WearDownloadError.STORAGE_FULL

    /** Removes the last error if it is the full storage ([setStorageFullError]); any other error stays. */
    fun clearStorageFullError() {
        if (isStorageFull) setLastError(null)
    }

    /**
     * Counts a run in which the phone was unreachable for a download. @return the count so far; after
     * [PHONE_ATTEMPTS] the job waits for the charger or for the phone to check in (Review V1).
     */
    fun recordPhoneUnreachable(): Int {
        val count = prefs.getInt(KEY_PHONE_FAILURES, 0) + 1
        prefs.edit { putInt(KEY_PHONE_FAILURES, count) }
        return count
    }

    /** The phone delivered or checked in: full attempts again. */
    fun clearPhoneUnreachable() {
        if (prefs.contains(KEY_PHONE_FAILURES) || prefs.contains(KEY_WAITING_PHONE)) {
            prefs.edit { remove(KEY_PHONE_FAILURES).remove(KEY_WAITING_PHONE) }
        }
    }

    /** After [PHONE_ATTEMPTS] runs without the phone the job waits for the charger; if the phone checks in, it continues right away. */
    var waitingForPhone: Boolean
        get() = prefs.getBoolean(KEY_WAITING_PHONE, false)
        set(value) = prefs.edit { putBoolean(KEY_WAITING_PHONE, value) }

    /**
     * Consecutive runs of the download job that ended with a retry (no Wi-Fi, server or phone unreachable).
     * Replaces WorkManager's `runAttemptCount`: it also counts stops by the system (such as the brief disconnect during
     * adaptive charging) and so lengthened the interval every time (Review W1).
     */
    val retryRuns: Int
        get() = prefs.getInt(KEY_RETRY_RUNS, 0)

    /** @return the count including this run. */
    fun recordRetry(): Int {
        val count = retryRuns + 1
        prefs.edit { putInt(KEY_RETRY_RUNS, count) }
        return count
    }

    /** A run ended without a retry, or a new job starts from scratch (new selection, charger). */
    fun clearRetries() {
        if (prefs.contains(KEY_RETRY_RUNS)) prefs.edit { remove(KEY_RETRY_RUNS) }
    }

    fun recordCoverMissing(key: String, now: Long = System.currentTimeMillis()) {
        coverMisses.edit { putLong(key, now) }
    }

    fun clearCoverMissing(key: String) {
        if (coverMisses.contains(key)) coverMisses.edit { remove(key) }
    }

    /** Whether the cover [key] was missing at the last attempt, less than [COVER_RETRY_MS] ago. */
    fun coverRecentlyMissing(key: String, now: Long = System.currentTimeMillis()): Boolean =
        now - coverMisses.getLong(key, Long.MIN_VALUE / 2) < COVER_RETRY_MS

    fun setWaitingForWifi(waiting: Boolean) {
        if (waiting == _waitingForWifi.value) return
        prefs.edit { putBoolean(KEY_WAITING_WIFI, waiting) }
        _waitingForWifi.value = waiting
    }

    private fun readSettings(): WearSettingsDto {
        val json = prefs.getString(KEY_SETTINGS, null) ?: return WearSettingsDto()
        return try {
            WearCodec.decode<WearSettingsDto>(json.encodeToByteArray())
        } catch (e: SerializationException) {
            Log.w(TAG, "Stored settings not readable, using defaults", e)
            WearSettingsDto()
        }
    }

    companion object {
        /** Failed attempts per song before the watch fetches the file from the phone. */
        const val SERVER_ATTEMPTS = 3

        /** Runs without a reachable phone before the job waits for the charger (Review V1, as with Wi-Fi). */
        const val PHONE_ATTEMPTS = 5

        private const val VIA_PHONE_PREFIX = "via_phone:"
        private const val DENIED_PREFIX = "denied:"

        /** Keys for [recordCoverMissing]. */
        fun albumCoverKey(albumId: Long) = "album:$albumId"
        fun bookCoverKey(bookId: Long) = "book:$bookId"

        private const val COVER_RETRY_MS = 6 * 60 * 60 * 1000L

        private const val TAG = "WatchState"
        private const val KEY_SETTINGS = "settings"
        private const val KEY_MISSING = "missing_for_storage"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_LAST_ERROR_STORAGE_FULL = "last_error_storage_full"
        private const val KEY_LAST_ERROR_CODE = "last_error_code"
        private const val KEY_LAST_ERROR_TITLE = "last_error_title"
        private const val KEY_LAST_ERROR_AT = "last_error_at"
        private const val KEY_LOAD_NOW = "load_now"
        private const val KEY_WAITING_WIFI = "waiting_wifi"
        private const val KEY_EXPLAINED_PERMISSIONS = "explained_permissions"
        private const val KEY_APPLIED_STAMP = "applied_phone_stamp"
        private const val KEY_RESTART_PENDING = "download_restart_pending"
        private const val KEY_PHONE_FAILURES = "phone_unreachable_runs"
        private const val KEY_WAITING_PHONE = "waiting_phone"
        private const val KEY_RETRY_RUNS = "retry_runs"
    }
}
