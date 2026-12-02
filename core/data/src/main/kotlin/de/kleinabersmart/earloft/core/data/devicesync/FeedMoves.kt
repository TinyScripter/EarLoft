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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a subscription of this device came from: the addresses it had before a feed move or "Switch source". They go out with the
 * subscription ([FeedPayload.previousUrls]), so another device that still holds the old address moves along instead of ending the
 * old subscription and starting a new one (`sync_konzept.md`, "Feed move").
 */
interface FeedMoves {
    /** The subscription at [oldUrl] now lives at [newUrl]. */
    suspend fun record(oldUrl: String, newUrl: String, now: Long = System.currentTimeMillis())

    /** The previous addresses of the subscriptions by their current [SyncKeys.feedKey], oldest first. */
    suspend fun previousUrls(): Map<String, List<String>>

    /** When the subscriptions moved last (device time), by their current [SyncKeys.feedKey]. */
    suspend fun movedAt(): Map<String, Long> = emptyMap()

    /** Nothing is recorded (tests, the watch). */
    object None : FeedMoves {
        override suspend fun record(oldUrl: String, newUrl: String, now: Long) = Unit
        override suspend fun previousUrls(): Map<String, List<String>> = emptyMap()
    }

    companion object {
        /** More than a few moves in a row don't happen; the oldest are forgotten. */
        const val MAX_PREVIOUS = 4

        /** After this, every device has long seen the move (as long as a tombstone lives). */
        const val TTL_MS = SyncMerge.TOMBSTONE_TTL_MS
    }
}

@Serializable
internal data class RecordedMove(val urls: List<String>, val at: Long)

/** [FeedMoves] in the preferences of the device sync (neither backed up nor synced: the records carry them). */
@Singleton
internal class DataStoreFeedMoves @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : FeedMoves {

    override suspend fun record(oldUrl: String, newUrl: String, now: Long) {
        val oldKey = SyncKeys.feedKey(oldUrl)
        val newKey = SyncKeys.feedKey(newUrl)
        // http → https of the same address is no move: both have one key.
        if (oldKey == newKey) return
        context.deviceSyncDataStore.edit { prefs ->
            val moves = decode(prefs[MOVES]).filterValues { now - it.at < FeedMoves.TTL_MS }.toMutableMap()
            // A move of a moved subscription keeps its history.
            val before = moves.remove(oldKey)?.urls.orEmpty()
            moves[newKey] = RecordedMove((before + oldUrl).distinct().takeLast(FeedMoves.MAX_PREVIOUS), now)
            prefs[MOVES] = syncJson.encodeToString(SERIALIZER, moves)
        }
    }

    override suspend fun previousUrls(): Map<String, List<String>> =
        decode(context.deviceSyncDataStore.data.first()[MOVES]).mapValues { it.value.urls }

    override suspend fun movedAt(): Map<String, Long> =
        decode(context.deviceSyncDataStore.data.first()[MOVES]).mapValues { it.value.at }

    private fun decode(text: String?): Map<String, RecordedMove> =
        text?.let { runCatching { syncJson.decodeFromString(SERIALIZER, it) }.getOrNull() }.orEmpty()

    private companion object {
        val MOVES = stringPreferencesKey("feed_moves")
        val SERIALIZER = MapSerializer(String.serializer(), RecordedMove.serializer())
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface FeedMovesModule {
    @Binds
    fun bindFeedMoves(moves: DataStoreFeedMoves): FeedMoves
}
