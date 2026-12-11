package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which share held each WebDAV scope ([LocalSyncState.shareIds]) at the last refresh of the [SyncLedger]. Two shares at the same
 * address share a scope; when the other one takes it over (one added or removed), the bookmarks recorded for it are missing from the
 * state for a moment, and must not go out as removals ([SyncLedger]).
 */
interface DavScopeHolders {
    /** `null` before the first [write]. */
    suspend fun read(): Map<String, String>?

    suspend fun write(holders: Map<String, String>)
}

/** In memory (tests). */
class MemoryDavScopeHolders : DavScopeHolders {
    private var holders: Map<String, String>? = null

    override suspend fun read(): Map<String, String>? = holders

    override suspend fun write(holders: Map<String, String>) {
        this.holders = holders
    }
}

/** [DavScopeHolders] in the preferences of the device sync (not backed up: the share IDs are this installation's). */
@Singleton
internal class DataStoreDavScopeHolders @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DavScopeHolders {
    override suspend fun read(): Map<String, String>? =
        context.deviceSyncDataStore.data.first()[HOLDERS]?.let { runCatching { syncJson.decodeFromString(SERIALIZER, it) }.getOrNull() }

    override suspend fun write(holders: Map<String, String>) {
        context.deviceSyncDataStore.edit { it[HOLDERS] = syncJson.encodeToString(SERIALIZER, holders) }
    }

    private companion object {
        val HOLDERS = stringPreferencesKey("dav_scope_holders")
        val SERIALIZER = MapSerializer(String.serializer(), String.serializer())
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface DavScopeHoldersModule {
    @Binds
    fun bindDavScopeHolders(holders: DataStoreDavScopeHolders): DavScopeHolders
}
