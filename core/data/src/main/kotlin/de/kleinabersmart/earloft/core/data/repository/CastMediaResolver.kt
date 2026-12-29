package de.kleinabersmart.earloft.core.data.repository

import android.net.Uri
import android.util.Log
import de.kleinabersmart.earloft.core.data.source.MusicDataSources
import de.kleinabersmart.earloft.core.database.dao.DownloadDao
import de.kleinabersmart.earloft.core.database.dao.LibraryDao
import de.kleinabersmart.earloft.core.database.model.PlayableSourceRow
import de.kleinabersmart.earloft.core.datasource.ExternalPlayback
import de.kleinabersmart.earloft.core.datasource.ExternalStream
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RemoteTranscoding
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.CancellationException
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a cast receiver needs to play a song. [streamUrl] and [coverUrl] contain
 * credentials – don't store, don't log. [sourceId]: the server the receiver loads from ([PhoneCastServer.SOURCE_ID] for files
 * from the phone, the share for a stream the phone relays, `null` for books and episodes from servers and feeds). [viaPhone]: the
 * receiver loads from the phone (its own file or a relayed stream), so a VPN on the phone can be what blocks it. [conversion]: set
 * if [streamUrl] is converted by the server.
 */
class CastMedia(
    val streamUrl: String,
    val mimeType: String,
    val coverUrl: String?,
    val sourceId: String? = null,
    val viaPhone: Boolean = false,
    val conversion: CastConversion? = null,
) {
    /** The same song as the server's own file; `null` if it isn't converted or the receiver can't play that file. */
    fun asOriginal(): CastMedia? =
        conversion?.original?.let { CastMedia(it.url, it.mimeType, coverUrl, sourceId, viaPhone) }

    override fun toString() = "CastMedia(mimeType=$mimeType, sourceId=$sourceId, viaPhone=$viaPhone)"
}

/**
 * What helps when the receiver can't jump in a converted song: [reloadable] as in [ExternalStream.reloadable], [original] the file
 * itself if the receiver can play it (perhaps not to its end).
 */
class CastConversion(val reloadable: Boolean, val original: ExternalStream?)

/**
 * Resolves songs for a cast receiver. The receiver loads by itself and doesn't know `earloft://`; therefore server
 * sources come first – even for downloaded songs, because the server stays reachable when the phone sleeps or
 * leaves the Wi-Fi. Server order as for playback ([SourcePreference]). If a song has no reachable
 * server, the phone serves it itself ([PhoneCastServer], Chromecast stage 2): the file on the device, otherwise the
 * download, otherwise it relays the stream of a server the receiver can't load from (a WebDAV share needs credentials
 * in a header, concept WebDAV 3.6). Whatever the receiver can't play is dropped (only a server can transcode).
 */
@Singleton
class CastMediaResolver @Inject constructor(
    private val libraryDao: LibraryDao,
    private val downloadDao: DownloadDao,
    private val registry: MusicDataSources,
    private val phone: PhoneCastServer,
) {
    /**
     * Songs without a usable source are missing from the result. [excludedSources]: servers the receiver couldn't reach
     * in this session (including [PhoneCastServer.SOURCE_ID]); songs fall back to the next one. [transcodeOgg]: the receiver breaks
     * off Ogg files before their end, so servers transcode them. The phone can't, its own Ogg files go out as they are.
     */
    suspend fun resolve(
        songIds: Collection<Long>,
        excludedSources: Set<String> = emptySet(),
        transcodeOgg: Boolean = false,
    ): Map<Long, CastMedia> {
        val result = HashMap<Long, CastMedia>()
        val forPhone = HashMap<Long, List<PlayableSourceRow>>()
        songIds.distinct().chunked(SQLITE_MAX_VARIABLES).forEach { chunk ->
            libraryDao.getPlayableSourcesOfSongs(chunk)
                .groupBy { it.songId }
                .forEach { (songId, rows) ->
                    val server = rows.filter { it.sourceType.isServer && it.sourceId !in excludedSources }
                        .sortedWith(SourcePreference)
                        .firstNotNullOfOrNull { castMedia(it, transcodeOgg) }
                    if (server != null) result[songId] = server else forPhone[songId] = rows
                }
        }
        if (forPhone.isNotEmpty() && PhoneCastServer.SOURCE_ID !in excludedSources) {
            val albums = forPhone.keys.chunked(SQLITE_MAX_VARIABLES)
                .flatMap { libraryDao.getAlbumIdsOfSongs(it) }
                .associate { it.songId to it.albumId }
            forPhone.forEach { (songId, rows) -> fromPhone(songId, rows, albums[songId], excludedSources)?.let { result[songId] = it } }
        }
        return result
    }

    private suspend fun castMedia(row: PlayableSourceRow, transcodeOgg: Boolean): CastMedia? {
        val source = registry[row.sourceId] as? ExternalPlayback ?: return null
        // Via Plex' relay only transcoded streams pass.
        val original = CastFormats.playableMimeType(row.mimeType)
            .takeUnless { (source as? RemoteTranscoding)?.onlyTranscoded == true }
            ?.let { ExternalStream(source.externalStreamUrl(row.remoteId), it) }
        val direct = original?.takeUnless { transcodeOgg && CastFormats.isOgg(it.mimeType) }
        val stream = direct ?: source.externalMp3Stream(row.remoteId, CastFormats.TRANSCODE_KBPS)
        return CastMedia(
            streamUrl = stream.url,
            mimeType = stream.mimeType,
            coverUrl = source.externalCoverUrl(row.coverRemoteId ?: row.remoteId, COVER_SIZE_PX),
            sourceId = row.sourceId,
            conversion = if (direct == null) CastConversion(stream.reloadable, original) else null,
        )
    }

    /**
     * A relayed stream carries its server as [CastMedia.sourceId], not the phone: if the phone can't reach the share, only that
     * share is excluded, while the phone's own files keep playing.
     */
    private suspend fun fromPhone(songId: Long, rows: List<PlayableSourceRow>, albumId: Long?, excludedSources: Set<String>): CastMedia? {
        val file = phoneFile(songId, rows)?.let { (uri, mimeType) ->
            phone.fileUrl(uri, mimeType)?.let { Triple(it, mimeType, PhoneCastServer.SOURCE_ID) }
        }
        val (url, mimeType, sourceId) = file ?: relayed(rows, excludedSources) ?: return null
        return CastMedia(url, mimeType, albumId?.let(phone::albumCoverUrl), sourceId, viaPhone = true)
    }

    /** The stream of a server without [ExternalPlayback], relayed by the phone; only in a format for the receiver. With its server. */
    private suspend fun relayed(rows: List<PlayableSourceRow>, excludedSources: Set<String>): Triple<String, String, String>? {
        for (row in rows.filter { it.sourceType.isServer && it.sourceId !in excludedSources }.sortedWith(SourcePreference)) {
            val mimeType = CastFormats.playableMimeType(row.mimeType) ?: continue
            val source = registry[row.sourceId]?.takeIf { it !is ExternalPlayback } ?: continue
            val location = try {
                source.resolvePlayback(row.remoteId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Source ${row.uid} not usable", e)
                null
            }
            if (location !is PlaybackLocation.Remote) continue
            // Without an address on the network the next source wouldn't get one either.
            return phone.relayUrl(location.uri, mimeType)?.let { Triple(it, mimeType, row.sourceId) }
        }
        return null
    }

    /** The file on the device (local source), otherwise the finished download – each only in a format for the receiver. */
    private suspend fun phoneFile(songId: Long, rows: List<PlayableSourceRow>): Pair<Uri, String>? {
        for (row in rows.filter { it.sourceType == SourceType.LOCAL }.sortedWith(SourcePreference)) {
            val mimeType = CastFormats.playableMimeType(row.mimeType) ?: continue
            val location = try {
                registry[row.sourceId]?.resolvePlayback(row.remoteId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Source ${row.uid} not usable", e)
                null
            }
            if (location is PlaybackLocation.LocalFile) return location.uri to mimeType
        }
        val server = rows.filter { it.sourceType.isServer }.sortedWith(SourcePreference)
        if (server.isEmpty()) return null
        val file = downloadDao.getDoneFilePaths(songId).map(::File).firstOrNull { it.isFile } ?: return null
        // A transcoded download has the format of its extension, otherwise that of the server file.
        val mimeType = CastFormats.mimeTypeOfFileName(file.name)
            ?: server.firstNotNullOfOrNull { CastFormats.playableMimeType(it.mimeType) }
            ?: return null
        return Uri.fromFile(file) to mimeType
    }

    private companion object {
        const val TAG = "CastMediaResolver"
        const val SQLITE_MAX_VARIABLES = 900
        const val COVER_SIZE_PX = 512
    }
}

/** Formats that cast receivers play themselves (Google Cast "Supported Media"); the server transcodes everything else. */
object CastFormats {
    /** Bitrate of the MP3 a server converts to. */
    const val TRANSCODE_KBPS = 320

    private val PLAYABLE = setOf(
        "audio/mpeg", "audio/mp3",
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp",
        "audio/flac", "audio/x-flac",
        "audio/ogg", "audio/opus", "audio/vorbis", "audio/webm",
        "audio/wav", "audio/x-wav", "audio/wave",
    )

    private val OGG = setOf("audio/ogg", "audio/opus", "audio/vorbis")

    /** The MIME type for the receiver, `null` = must be transcoded (also for an unknown type). */
    fun playableMimeType(mimeType: String?): String? =
        mimeType?.lowercase()?.substringBefore(';')?.trim()?.takeIf { it in PLAYABLE }

    /** Whether [mimeType] stands for an Ogg file; servers and scanners name Opus and Vorbis files by the container or the codec. */
    fun isOgg(mimeType: String?): Boolean = mimeType in OGG

    /** The MIME type of a download by its extension (see `DownloadStorage.extensionFor`); `null` if unknown. */
    fun mimeTypeOfFileName(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "m4b", "mp4", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> null
    }
}
