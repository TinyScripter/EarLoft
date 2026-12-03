package de.kleinabersmart.earloft.wear

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.wearable.DataClient
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.data.wear.WatchBookmark
import de.kleinabersmart.earloft.core.data.wear.WatchBookmarkImporter
import de.kleinabersmart.earloft.core.data.wear.WatchEpisodeImporter
import de.kleinabersmart.earloft.core.data.wear.WatchEpisodeListening
import de.kleinabersmart.earloft.core.data.wear.WatchEpisodeProgress
import de.kleinabersmart.earloft.core.data.wear.WatchPlay
import de.kleinabersmart.earloft.core.data.wear.WatchPlayImporter
import de.kleinabersmart.earloft.core.wearsync.WearBookmarkDto
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearEpisodeReportDto
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearPlaysDto
import de.kleinabersmart.earloft.core.wearsync.delete
import de.kleinabersmart.earloft.core.wearsync.exists
import de.kleinabersmart.earloft.core.wearsync.payloadsUnder
import de.kleinabersmart.earloft.ui.spoken.bookmarkTitle
import kotlinx.serialization.SerializationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Listening history, episode/book progress and bookmarks the watch leaves as DataItems (Wear concept 4): imported (each package once,
 * by its ID) and then deleted. Normally from [PhoneWearListenerService.onDataChanged]; [catchUp] at app start reads what is
 * still lying around because the event never arrived (app force-stopped, review G51). While a restore holds the watch
 * ([UserDataBackup.holdsWatch]), a packet naming a song, episode or book not known here yet stays until it lets go: otherwise
 * that listening would be lost (review5 P1).
 */
@Singleton
class WatchPackets @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dataClient: DataClient,
    private val playImporter: WatchPlayImporter,
    private val episodeImporter: WatchEpisodeImporter,
    private val bookmarkImporter: WatchBookmarkImporter,
    private val books: BookRepository,
    private val userDataBackup: UserDataBackup,
) {
    private val gate = PacketGate()

    suspend fun catchUp() {
        val plays = dataClient.payloadsUnder(WearPaths.PLAYS_PREFIX)
        val episodes = dataClient.payloadsUnder(WearPaths.EPISODES_PREFIX)
        val bookmarks = dataClient.payloadsUnder(WearPaths.BOOKMARKS_PREFIX)
        if (plays.isEmpty() && episodes.isEmpty() && bookmarks.isEmpty()) return
        Log.i(TAG, "Catching up on ${plays.size} history, ${episodes.size} progress and ${bookmarks.size} bookmark packages from the watch")
        plays.forEach { (uri, payload) -> importPlays(uri, payload) }
        episodes.forEach { (uri, payload) -> importEpisodes(uri, payload) }
        bookmarks.forEach { (uri, payload) -> importBookmark(uri, payload) }
    }

    suspend fun importPlays(uri: Uri, payload: ByteArray) = gate.once(uri.toString(), { dataClient.exists(uri) }) {
        val packet = try {
            WearCodec.decode<WearPlaysDto>(payload)
        } catch (e: SerializationException) {
            Log.w(TAG, "$uri not readable", e)
            // A broken package would otherwise stay around forever.
            dataClient.delete(uri)
            return@once
        }
        val plays = packet.plays.map { WatchPlay(it.songUid, it.playedAt, it.listenedMs) }
        val imported = playImporter.import(packet.packetId, plays, deferUnknown = userDataBackup.holdsWatch.value)
        if (imported == null) {
            Log.d(TAG, "Packet ${packet.packetId} kept: songs not restored yet")
            return@once
        }
        Log.d(TAG, "Packet ${packet.packetId}: $imported of ${packet.plays.size} plays imported")
        dataClient.delete(uri)
    }

    suspend fun importEpisodes(uri: Uri, payload: ByteArray) = gate.once(uri.toString(), { dataClient.exists(uri) }) {
        val report = try {
            WearCodec.decode<WearEpisodeReportDto>(payload)
        } catch (e: SerializationException) {
            Log.w(TAG, "$uri not readable", e)
            dataClient.delete(uri)
            return@once
        }
        val applied = episodeImporter.import(
            packetId = report.packetId,
            progress = report.progress.map {
                val p = it.progress
                WatchEpisodeProgress(it.feedId, it.guid, p.positionMs, p.durationMs, p.finished, p.speed, p.updatedAt, p.skipSilence, p.volumeBoostDb)
            },
            listening = report.listening.map { WatchEpisodeListening(it.feedId, it.guid, it.listenedMs, it.at) },
            deferUnknown = userDataBackup.holdsWatch.value,
        )
        if (applied == null) {
            Log.d(TAG, "Packet ${report.packetId} kept: episodes or books not restored yet")
            return@once
        }
        Log.d(TAG, "Packet ${report.packetId} (episodes/books): $applied of ${report.progress.size} progress entries, ${report.listening.size} listening times")
        dataClient.delete(uri)
    }

    /** A bookmark set on the watch: named like one set in the player here (chapter and time, in this device's language). */
    suspend fun importBookmark(uri: Uri, payload: ByteArray) = gate.once(uri.toString(), { dataClient.exists(uri) }) {
        val dto = try {
            WearCodec.decode<WearBookmarkDto>(payload)
        } catch (e: SerializationException) {
            Log.w(TAG, "$uri not readable", e)
            dataClient.delete(uri)
            return@once
        }
        val handled = bookmarkImporter.import(
            WatchBookmark(dto.packetId, dto.feedId, dto.guid, dto.positionMs, dto.createdAt),
            deferUnknown = userDataBackup.holdsWatch.value,
        ) { bookId, positionMs -> bookmarkTitle(context.resources, books.timeline(bookId), positionMs) }
        if (!handled) {
            Log.d(TAG, "Bookmark ${dto.packetId} kept: episode or book not restored yet")
            return@once
        }
        dataClient.delete(uri)
    }

    private companion object {
        const val TAG = "WatchPackets"
    }
}
