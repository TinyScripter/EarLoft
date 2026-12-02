package de.kleinabersmart.earloft.core.data.devicesync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Subscriptions of other devices that failed here: when they may be tried again ([retryAt], by feed key, device time) and which ask
 * for a login ([loginNeeded]). See [SyncApplier.feedsNeedingLogin].
 */
data class FeedWaitState(val retryAt: Map<String, Long> = emptyMap(), val loginNeeded: Set<String> = emptySet())

/**
 * Keeps [FeedWaitState] between processes: in memory only, a new process asked every protected or unreachable feed again at its
 * first run, and the hint about a login was gone until then (review6 9.3, X22).
 */
interface FeedWaits {
    val loginNeeded: Flow<Set<String>>

    suspend fun read(): FeedWaitState

    suspend fun write(state: FeedWaitState)
}

/** In memory (tests). */
class MemoryFeedWaits : FeedWaits {
    private val state = MutableStateFlow(FeedWaitState())

    override val loginNeeded: Flow<Set<String>> = state.map { it.loginNeeded }

    override suspend fun read(): FeedWaitState = state.value

    override suspend fun write(state: FeedWaitState) {
        this.state.value = state
    }
}

/** [FeedWaits] in the preferences of the device sync (not backed up: a restored wait would belong to another device). */
@Singleton
internal class DataStoreFeedWaits @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : FeedWaits {
    override val loginNeeded: Flow<Set<String>> = context.deviceSyncDataStore.data.map { it[LOGIN_NEEDED].orEmpty() }

    override suspend fun read(): FeedWaitState {
        val prefs = context.deviceSyncDataStore.data.first()
        val retryAt = prefs[RETRY_AT]?.let { runCatching { syncJson.decodeFromString(SERIALIZER, it) }.getOrNull() }.orEmpty()
        return FeedWaitState(retryAt, prefs[LOGIN_NEEDED].orEmpty())
    }

    override suspend fun write(state: FeedWaitState) {
        context.deviceSyncDataStore.edit { prefs ->
            prefs[RETRY_AT] = syncJson.encodeToString(SERIALIZER, state.retryAt)
            prefs[LOGIN_NEEDED] = state.loginNeeded
        }
    }

    private companion object {
        val RETRY_AT = stringPreferencesKey("feed_retry_at")
        val LOGIN_NEEDED = stringSetPreferencesKey("feeds_login_needed")
        val SERIALIZER = MapSerializer(String.serializer(), Long.serializer())
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface FeedWaitsModule {
    @Binds
    fun bindFeedWaits(waits: DataStoreFeedWaits): FeedWaits
}
