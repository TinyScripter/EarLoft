package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings of the device sync. Neither in the full backup nor in the Android backup (`sync_konzept.md` 7): a restored
 * installation connects like a new one.
 */
internal val Context.deviceSyncDataStore: DataStore<Preferences> by preferencesDataStore(name = "device_sync")

/** The connected gpodder or Nextcloud account; the password is in the [SecretStore]. */
data class GpodderAccount(
    val dialect: GpodderDialect,
    val baseUrl: String,
    val username: String,
    /** This device on the server (gpodder API v2): `earloft-` and the start of [DeviceIdentity.deviceId]. */
    val deviceId: String,
) {
    /** The account on its server, the same for every device of it. */
    val key: String get() = "${dialect.name} $baseUrl $username"
}

@Singleton
class DeviceSyncSettings @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val secrets: SecretStore,
) {
    /** `null` while no account is connected. */
    val gpodder: Flow<GpodderAccount?> = context.deviceSyncDataStore.data.map { prefs ->
        val dialect = GpodderDialect.entries.firstOrNull { it.name == prefs[GPODDER_DIALECT] } ?: return@map null
        GpodderAccount(dialect, prefs[GPODDER_URL] ?: return@map null, prefs[GPODDER_USER] ?: return@map null, prefs[GPODDER_DEVICE].orEmpty())
    }

    suspend fun gpodderPassword(): String? = secrets.get(GPODDER_SECRET)

    suspend fun setGpodder(account: GpodderAccount, password: String) {
        secrets.put(GPODDER_SECRET, password)
        context.deviceSyncDataStore.edit { prefs ->
            prefs[GPODDER_DIALECT] = account.dialect.name
            prefs[GPODDER_URL] = account.baseUrl
            prefs[GPODDER_USER] = account.username
            prefs[GPODDER_DEVICE] = account.deviceId
        }
    }

    suspend fun clearGpodder() {
        context.deviceSyncDataStore.edit { prefs ->
            prefs.remove(GPODDER_DIALECT)
            prefs.remove(GPODDER_URL)
            prefs.remove(GPODDER_USER)
            prefs.remove(GPODDER_DEVICE)
        }
        secrets.remove(GPODDER_SECRET)
    }

    suspend fun currentGpodder(): GpodderAccount? = gpodder.first()

    /**
     * The account ([GpodderAccount.key]) whose server brought the records with the origin `gpodder` (the last that answered a pull);
     * kept on disconnecting (review6 9.3, X18).
     */
    suspend fun gpodderOrigin(): String? = context.deviceSyncDataStore.data.first()[GPODDER_ORIGIN]

    suspend fun setGpodderOrigin(key: String) {
        context.deviceSyncDataStore.edit { it[GPODDER_ORIGIN] = key }
    }

    /** Sync via Google Drive is on (access granted at least once; it may need the user's consent again). */
    val driveEnabled: Flow<Boolean> = context.deviceSyncDataStore.data.map { it[DRIVE_ENABLED] == true }

    suspend fun currentDriveEnabled(): Boolean = driveEnabled.first()

    /** Turning it off also forgets the account shown for it. */
    suspend fun setDriveEnabled(enabled: Boolean) {
        context.deviceSyncDataStore.edit {
            it[DRIVE_ENABLED] = enabled
            if (!enabled) it.remove(DRIVE_ACCOUNT)
        }
    }

    /** The Google account that Drive access was granted for (e-mail address), `null` if not known (review6 X25). */
    val driveAccount: Flow<String?> = context.deviceSyncDataStore.data.map { it[DRIVE_ACCOUNT] }

    suspend fun setDriveAccount(account: String?) {
        context.deviceSyncDataStore.edit { if (account == null) it.remove(DRIVE_ACCOUNT) else it[DRIVE_ACCOUNT] = account }
    }

    /** The offset of the device clock the last exchange found ([ClockOffset]), 0 if none yet. */
    suspend fun clockOffset(): Long = context.deviceSyncDataStore.data.first()[CLOCK_OFFSET] ?: 0L

    suspend fun setClockOffset(offsetMs: Long) {
        context.deviceSyncDataStore.edit { it[CLOCK_OFFSET] = offsetMs }
    }

    private companion object {
        val CLOCK_OFFSET = longPreferencesKey("clock_offset_ms")
        val GPODDER_DIALECT = stringPreferencesKey("gpodder_dialect")
        val GPODDER_URL = stringPreferencesKey("gpodder_url")
        val GPODDER_USER = stringPreferencesKey("gpodder_user")
        val GPODDER_DEVICE = stringPreferencesKey("gpodder_device")
        val GPODDER_ORIGIN = stringPreferencesKey("gpodder_origin")
        const val GPODDER_SECRET = "devicesync:gpodder"
        val DRIVE_ENABLED = booleanPreferencesKey("drive_enabled")
        val DRIVE_ACCOUNT = stringPreferencesKey("drive_account")
    }
}
