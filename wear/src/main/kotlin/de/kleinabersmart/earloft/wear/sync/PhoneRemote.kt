package de.kleinabersmart.earloft.wear.sync

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.MessageClient
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearRemoteAction
import de.kleinabersmart.earloft.core.wearsync.WearRemoteChaptersDto
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommand
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommandResult
import de.kleinabersmart.earloft.core.wearsync.WearRemoteEpisodesRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteEpisodesResult
import de.kleinabersmart.earloft.core.wearsync.WearRemoteLibraryDto
import de.kleinabersmart.earloft.core.wearsync.WearRemoteListKind
import de.kleinabersmart.earloft.core.wearsync.WearRemotePlayRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteStateDto
import de.kleinabersmart.earloft.core.wearsync.WearRemoteSubscription
import de.kleinabersmart.earloft.core.wearsync.WearRemoteTracksRequest
import de.kleinabersmart.earloft.core.wearsync.WearRemoteTracksResult
import de.kleinabersmart.earloft.core.wearsync.assetPayloadsAt
import de.kleinabersmart.earloft.core.wearsync.changesAt
import de.kleinabersmart.earloft.core.wearsync.Reply
import de.kleinabersmart.earloft.core.wearsync.payloadsAt
import de.kleinabersmart.earloft.core.wearsync.sendAndAwait
import de.kleinabersmart.earloft.core.wearsync.sendAndAwaitReply
import de.kleinabersmart.earloft.core.wearsync.sendPayload
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** The phone as a remote control (Wear concept 15): what it plays, what it has, and commands to it. */
@Singleton
class PhoneRemote @Inject constructor(
    private val dataClient: DataClient,
    private val messageClient: MessageClient,
    private val phoneConnection: PhoneConnection,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    /** The subscription at the phone, once for all observed flows ([subscribed]). */
    private val remoteSubscription = RemoteSubscription(
        connected = phoneConnection.status.map { it is PhoneStatus.Connected },
        send = { sendToPhone(WearPaths.REMOTE_SUBSCRIBE, ByteArray(0)) },
        scope = applicationScope,
    )

    /** [RemoteSubscription.awaitingReport]: the last state of the phone may be minutes old (review5 P64). */
    val awaitingReport: Flow<Boolean> = remoteSubscription.awaitingReport

    /** What the phone is playing; `null` as long as it has not reported anything. */
    val state: Flow<WearRemoteStateDto?> = dataClient.changesAt(WearPaths.REMOTE_STATE)
        .subscribed()
        .map { dataClient.payloadsAt(WearPaths.REMOTE_STATE).values.firstOrNull()?.let(::decodeState) }
        .onEach { dto -> if (dto != null) remoteSubscription.onReport(dto.sampledAt) }
        .distinctUntilChanged()

    /**
     * Cover of the current album or book as ([WearRemoteStateDto.coverKey], image); the image is `null` if the
     * phone has none.
     */
    val cover: Flow<Pair<Long, Bitmap?>?> = dataClient.changesAt(WearPaths.REMOTE_COVER)
        .subscribed()
        .map {
            val (albumId, jpeg) = dataClient.payloadsAt(WearPaths.REMOTE_COVER).values.firstNotNullOfOrNull { WearCodec.decodeCover(it) }
                ?: return@map null
            albumId to withContext(Dispatchers.Default) { if (jpeg.isEmpty()) null else BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) }
        }
        .distinctUntilChanged { old, new -> old?.first == new?.first && (old?.second == null) == (new?.second == null) }

    /** Chapters of the book or episode the phone is playing (or last played); `null` as long as it has not written any. */
    val chapters: Flow<WearRemoteChaptersDto?> = dataClient.changesAt(WearPaths.REMOTE_CHAPTERS)
        .subscribed()
        .map {
            dataClient.payloadsAt(WearPaths.REMOTE_CHAPTERS).values.firstOrNull()?.let { bytes ->
                try {
                    WearCodec.decodeCompressed<WearRemoteChaptersDto>(bytes)
                } catch (e: SerializationException) {
                    Log.w(TAG, "Chapters from the phone not readable", e)
                    null
                } catch (e: java.io.IOException) {
                    Log.w(TAG, "Chapters from the phone not readable", e)
                    null
                }
            }
        }
        .distinctUntilChanged()

    /**
     * Albums, artists, playlists, subscriptions and books of the phone; `null` as long as the phone has not written them. Reading,
     * unpacking and decoding (a few hundred KB for large libraries) run off the main thread (Review V6).
     */
    val library: Flow<WearRemoteLibraryDto?> = dataClient.changesAt(WearPaths.REMOTE_LIBRARY)
        .subscribed()
        .map {
            dataClient.assetPayloadsAt(WearPaths.REMOTE_LIBRARY).values.firstOrNull()?.let { bytes ->
                try {
                    WearCodec.decodeCompressed<WearRemoteLibraryDto>(bytes)
                } catch (e: SerializationException) {
                    Log.w(TAG, "Library index not readable", e)
                    null
                } catch (e: java.io.IOException) {
                    Log.w(TAG, "Library index not readable", e)
                    null
                }
            }
        }
        .flowOn(Dispatchers.Default)

    /**
     * Subscribes the watch at the phone as long as [this] is being collected. The phone writes state, cover and library index only
     * for subscribed watches; this way not every track change on the phone wakes the watch app. The subscription is valid for
     * [WearRemoteSubscription.TTL_MS] and is renewed every [WearRemoteSubscription.RENEW_MS].
     */
    private fun <T> Flow<T>.subscribed(): Flow<T> = channelFlow {
        launch { remoteSubscription.active.collect() }
        collect { send(it) }
    }

    /** @return `false` if no phone was reachable or sending failed. */
    suspend fun send(action: WearRemoteAction, value: Long = 0): Boolean =
        sendToPhone(WearPaths.REMOTE_COMMAND, WearCodec.encode(WearRemoteCommand(action, value)))

    /**
     * Sends [action] and waits for the phone's [WearRemoteCommandResult] (review6 9.19 R14): for commands whose outcome the watch
     * shows, a bookmark or a mix.
     */
    suspend fun ask(action: WearRemoteAction): CommandAnswer {
        val nodeId = phoneConnection.connectedPhoneNodeId() ?: return CommandAnswer.NotSent
        val requestId = UUID.randomUUID().toString()
        val reply = messageClient.sendAndAwaitReply(
            nodeId = nodeId,
            path = WearPaths.REMOTE_COMMAND,
            payload = WearCodec.encode(WearRemoteCommand(action, requestId = requestId)),
            responsePath = WearPaths.REMOTE_COMMAND_RESULT,
            timeoutMs = if (action == WearRemoteAction.START_MIX) MIX_TIMEOUT_MS else COMMAND_TIMEOUT_MS,
        ) { decodeCommandResult(it)?.requestId == requestId }
        return commandAnswerOf(reply, ::decodeCommandResult).also {
            if (it == CommandAnswer.NoAnswer) Log.w(TAG, "No answer to $action")
        }
    }

    private fun decodeCommandResult(bytes: ByteArray): WearRemoteCommandResult? = try {
        WearCodec.decode<WearRemoteCommandResult>(bytes)
    } catch (e: SerializationException) {
        Log.w(TAG, "Command result not readable", e)
        null
    }

    suspend fun play(request: WearRemotePlayRequest): Boolean = sendToPhone(WearPaths.REMOTE_PLAY, WearCodec.encode(request))

    /**
     * Queries the tracks of a list from the phone. `null` if the phone is unreachable or does not answer in
     * time; otherwise the answer (with [WearRemoteTracksResult.found] = `false` the list no longer exists).
     */
    suspend fun tracks(kind: WearRemoteListKind, refId: Long?): WearRemoteTracksResult? {
        val nodeId = phoneConnection.connectedPhoneNodeId() ?: return null
        val requestId = UUID.randomUUID().toString()
        val answer = messageClient.sendAndAwait(
            nodeId = nodeId,
            path = WearPaths.REMOTE_TRACKS_REQUEST,
            payload = WearCodec.encode(WearRemoteTracksRequest(requestId, kind, refId)),
            responsePath = WearPaths.REMOTE_TRACKS_RESULT,
            timeoutMs = TRACKS_TIMEOUT_MS,
        ) { decodeTracks(it)?.requestId == requestId } ?: run {
            Log.w(TAG, "No track list from $kind/$refId")
            return null
        }
        return decodeTracks(answer)
    }

    /**
     * Queries the episodes of a subscription from the phone (Wear concept 17). `null` if the phone is unreachable or does not
     * answer in time.
     */
    suspend fun episodes(feedId: String): WearRemoteEpisodesResult? {
        val nodeId = phoneConnection.connectedPhoneNodeId() ?: return null
        val requestId = UUID.randomUUID().toString()
        val answer = messageClient.sendAndAwait(
            nodeId = nodeId,
            path = WearPaths.REMOTE_EPISODES_REQUEST,
            payload = WearCodec.encode(WearRemoteEpisodesRequest(requestId, feedId)),
            responsePath = WearPaths.REMOTE_EPISODES_RESULT,
            timeoutMs = TRACKS_TIMEOUT_MS,
        ) { decodeEpisodes(it)?.requestId == requestId } ?: run {
            Log.w(TAG, "No episodes from $feedId")
            return null
        }
        return decodeEpisodes(answer)
    }

    private fun decodeEpisodes(bytes: ByteArray): WearRemoteEpisodesResult? = try {
        WearCodec.decodeCompressed<WearRemoteEpisodesResult>(bytes)
    } catch (e: SerializationException) {
        Log.w(TAG, "Episode list not readable", e)
        null
    } catch (e: java.io.IOException) {
        Log.w(TAG, "Episode list not readable", e)
        null
    }

    private fun decodeTracks(bytes: ByteArray): WearRemoteTracksResult? = try {
        WearCodec.decodeCompressed<WearRemoteTracksResult>(bytes)
    } catch (e: SerializationException) {
        Log.w(TAG, "Track list not readable", e)
        null
    } catch (e: java.io.IOException) {
        Log.w(TAG, "Track list not readable", e)
        null
    }

    private suspend fun sendToPhone(path: String, payload: ByteArray): Boolean {
        val nodeId = phoneConnection.connectedPhoneNodeId() ?: return false
        return messageClient.sendPayload(nodeId, path, payload)
    }

    private fun decodeState(bytes: ByteArray): WearRemoteStateDto? = try {
        WearCodec.decode<WearRemoteStateDto>(bytes)
    } catch (e: SerializationException) {
        Log.w(TAG, "Phone state not readable", e)
        null
    }

    private companion object {
        const val TAG = "PhoneRemote"
        const val TRACKS_TIMEOUT_MS = 10_000L

        /** A mix waits up to 1.2 s for the server's suggestions; a bookmark is stored at once. */
        const val COMMAND_TIMEOUT_MS = 5_000L

        /**
         * The phone answers a mix once it is built: server suggestions, its library and, while casting, the cast addresses of every
         * candidate; with a slow server that took longer than [COMMAND_TIMEOUT_MS], and the watch said "no answer" for a mix that
         * started (user, 2026-12-04).
         */
        const val MIX_TIMEOUT_MS = 20_000L
    }
}

/**
 * The watch's reading of the [reply] to a command: a message that never left the watch (the phone dropped out within the node
 * cache) is "not sent", not "no answer", which reads as "maybe done" (review6 9.19 recheck).
 */
internal fun commandAnswerOf(reply: Reply, decode: (ByteArray) -> WearRemoteCommandResult?): CommandAnswer = when (reply) {
    Reply.NotSent -> CommandAnswer.NotSent
    Reply.NoReply -> CommandAnswer.NoAnswer
    is Reply.Received -> decode(reply.bytes)?.let { CommandAnswer.Answered(it) } ?: CommandAnswer.NoAnswer
}

/** What came of a command sent with [PhoneRemote.ask]. */
sealed interface CommandAnswer {
    /** No phone connected, nothing went out. */
    data object NotSent : CommandAnswer

    /** Sent, but the phone didn't answer in time (or sending failed on the way). */
    data object NoAnswer : CommandAnswer

    /** Sent to a phone that carries commands out without answering (an older version, review7 O11); as the watch said before. */
    data object SentOnly : CommandAnswer

    data class Answered(val result: WearRemoteCommandResult) : CommandAnswer
}
