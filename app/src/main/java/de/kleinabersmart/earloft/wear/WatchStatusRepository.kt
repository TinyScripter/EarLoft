package de.kleinabersmart.earloft.wear

import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.MessageClient
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearStatusDto
import de.kleinabersmart.earloft.core.wearsync.changesAt
import de.kleinabersmart.earloft.core.wearsync.payloadsAt
import de.kleinabersmart.earloft.core.wearsync.sendPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.serialization.SerializationException
import javax.inject.Inject
import javax.inject.Singleton

/** The watch's last status report: storage and progress per selection ([WearPaths.WATCH_STATUS]). */
@Singleton
class WatchStatusRepository @Inject constructor(private val dataClient: DataClient, private val messageClient: MessageClient) {

    /** `null` as long as the watch hasn't reported anything yet. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val status: Flow<WearStatusDto?> = dataClient.changesAt(WearPaths.WATCH_STATUS)
        .mapLatest {
            latestStatus(dataClient.payloadsAt(WearPaths.WATCH_STATUS).values)
        }
        .distinctUntilChanged()

    /** Lets the watch try its failed downloads again ([WearPaths.WATCH_RETRY]). @return `false` if it can't be reached right now. */
    suspend fun retryDownloads(): Boolean {
        val watches = dataClient.payloadsAt(WearPaths.WATCH_STATUS).keys
        return watches.map { messageClient.sendPayload(it, WearPaths.WATCH_RETRY, ByteArray(0)) }.any { it }
    }

    internal companion object {
        private const val TAG = "WatchStatusRepository"

        /** The report of a watch used earlier stays in the data layer: the newest one counts. */
        fun latestStatus(payloads: Collection<ByteArray>): WearStatusDto? = payloads.mapNotNull { payload ->
            try {
                WearCodec.decode<WearStatusDto>(payload)
            } catch (e: SerializationException) {
                Log.w(TAG, "Status report of the watch not readable", e)
                null
            }
        }.maxByOrNull { it.updatedAt }
    }
}
