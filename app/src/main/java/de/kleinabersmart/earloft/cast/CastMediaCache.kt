package de.kleinabersmart.earloft.cast

import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import de.kleinabersmart.earloft.core.data.repository.CastMedia
import de.kleinabersmart.earloft.core.data.repository.CastFormats
import de.kleinabersmart.earloft.core.data.repository.CastMediaResolver
import de.kleinabersmart.earloft.core.data.repository.PhoneCastServer
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.playback.SpokenCastSource
import de.kleinabersmart.earloft.core.playback.songId
import de.kleinabersmart.earloft.core.playback.spokenCastSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cast addresses of the songs in the queue. Media3's [CastMediaItemConverter] has to return
 * synchronously; that's why they are resolved in advance ([prepare]) – for the whole queue when a cast session
 * starts, for the new songs when enqueuing. Kept in memory only, because the addresses contain credentials.
 * Likewise the keys of the Audiobookshelf servers for books and episodes ([prepareServerKeys]).
 * If the receiver can't reach a music server, that server stays excluded until the session ends ([exclude]).
 */
@Singleton
class CastMediaCache @Inject constructor(
    private val resolver: CastMediaResolver,
    private val audiobookshelf: AudiobookshelfServers,
    private val phone: PhoneCastServer,
    private val oggModels: OggBreakOffModels,
) {
    /** `media == null`: the song can't be cast (only on the phone). */
    private class Entry(val media: CastMedia?)

    private val entries = ConcurrentHashMap<Long, Entry>()

    /** Servers the receiver couldn't reach in this session. */
    private val excluded: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Model name of the session's receiver. */
    @Volatile
    private var receiverModel: String? = null

    /**
     * The session's receiver breaks off Ogg files: known from its model ([breaksOffOgg]), or seen in this session ([avoidOgg]) or an
     * earlier one ([OggBreakOffModels]).
     */
    @Volatile
    private var transcodeOgg = false

    /** Key per Audiobookshelf server; `null` until loaded. */
    @Volatile
    private var serverKeys: Map<String, String>? = null

    /**
     * With OpenID sign-in the access token is valid for at most an hour and the receiver can't refresh it: it gets
     * one that is valid for at least another half hour (concept 12.11, known risk with long titles).
     */
    suspend fun prepareServerKeys() {
        serverKeys = audiobookshelf.allIncludingDisabled().associate { it.serverId to (audiobookshelf.freshToken(it.serverId) ?: it.token) }
    }

    /**
     * Changes with [startSession], [exclude] and [avoidOgg]: a [prepare] that started before must not write its stale result
     * afterwards (review2 J78).
     */
    private val generation = AtomicInteger()

    suspend fun prepare(songIds: Collection<Long>) {
        val missing = songIds.filterNot(entries::containsKey).distinct()
        if (missing.isEmpty()) return
        val started = generation.get()
        val resolved = resolver.resolve(missing, excluded.toSet(), transcodeOgg)
        if (generation.get() != started) return
        missing.forEach { entries[it] = Entry(resolved[it]) }
    }

    /**
     * The receiver can't reach [sourceId]: [prepare] re-resolves songs from there using the next server.
     * @return `false` if the server was already excluded.
     */
    fun exclude(sourceId: String): Boolean {
        if (!excluded.add(sourceId)) return false
        generation.incrementAndGet()
        entries.entries.removeIf { it.value.media?.sourceId == sourceId }
        return true
    }

    /**
     * The receiver broke off an Ogg file although its model isn't known for it ([breaksOffOgg]): for the rest of the session, and in
     * later ones with this model ([OggBreakOffModels]), servers transcode Ogg, and [prepare] re-resolves the songs they would have sent as Ogg. The phone's own files stay as they are.
     * @return `false` if servers already transcode it.
     */
    fun avoidOgg(): Boolean {
        if (transcodeOgg) return false
        transcodeOgg = true
        oggModels.remember(receiverModel)
        generation.incrementAndGet()
        entries.entries.removeIf { entry -> entry.value.media?.let { CastFormats.isOgg(it.mimeType) && !it.viaPhone } == true }
        return true
    }

    /** Main thread. The song [withOriginal] sends as its own file. */
    private var originalSong: Long? = null

    /**
     * Main thread. While [send] runs, [songId] goes out as the server's own file instead of converted ([CastMedia.asOriginal]). Only
     * then: the next time it is sent, it is converted again and plays to its end.
     */
    fun withOriginal(songId: Long, send: () -> Unit) {
        originalSong = songId
        try {
            send()
        } finally {
            originalSong = null
        }
    }

    /** Synchronous for Media3; anything not prepared is loaded blocking (should be rare). */
    fun prepareBlocking(songIds: Collection<Long>) {
        if (songIds.all(entries::containsKey)) return
        Log.w(TAG, "Cast addresses not prepared, loading ${songIds.size} songs blocking")
        runBlocking(Dispatchers.IO) { prepare(songIds) }
    }

    fun get(songId: Long): CastMedia? {
        prepareBlocking(listOf(songId))
        return entries[songId]?.media
    }

    fun isCastable(songId: Long): Boolean = get(songId) != null

    /** Song or book/episode; `null` if the receiver can't load it (e.g. only on the phone). */
    fun get(item: MediaItem): CastMedia? {
        val songId = item.songId ?: return item.spokenCastSource?.let(::spoken)
        val media = get(songId)
        return media?.takeIf { songId == originalSong }?.asOriginal() ?: media
    }

    fun isCastable(item: MediaItem): Boolean = get(item) != null

    /**
     * Books and episodes need no preparation other than the Audiobookshelf server's key: the receiver can't
     * send headers, so it is appended to the address as `token` (in memory only, never stored or logged).
     */
    private fun spoken(source: SpokenCastSource): CastMedia? {
        val url = source.url.toUri()
        if (url.scheme == "content" || url.scheme == "file") return fromPhone(url, source)
        if (url.scheme != "http" && url.scheme != "https") return null
        source.relayedFrom?.let { share -> return relayed(url, source, share) }
        val apiKey = source.absServerId?.let { id -> serverKeys()[id] ?: return null }
        fun withKey(address: String): String =
            if (apiKey == null) address else address.toUri().buildUpon().appendQueryParameter("token", apiKey).build().toString()
        return CastMedia(
            streamUrl = withKey(source.url),
            mimeType = CastFormats.playableMimeType(source.mimeType) ?: guessMimeType(url.lastPathSegment),
            // Audiobookshelf serves covers without authentication (checked 2026-11-08: cover 200, book data 401). No key,
            // because cover addresses in the cast metadata are also loaded by other devices (Google Home, media controls of other phones).
            coverUrl = source.coverUrl,
        )
    }

    /**
     * Like [prepareBlocking]: normally the keys are already loaded when the session starts. Otherwise the stored ones,
     * without refreshing: that would go over the network (with OpenID up to the connection timeout per server) and block the main thread
     * (review D10). A token that is barely valid is replaced as soon as [prepareServerKeys] has finished.
     */
    private fun serverKeys(): Map<String, String> = serverKeys ?: run {
        Log.w(TAG, "Server keys not prepared, using the stored ones")
        val stored = runBlocking(Dispatchers.IO) { audiobookshelf.allIncludingDisabled().associate { it.serverId to it.token } }
        // Only if [prepareServerKeys] hasn't finished in the meantime.
        serverKeys ?: stored.also { serverKeys = it }
    }

    /**
     * Book or episode from the device: the phone serves the file and cover itself (Chromecast stage 2). Only formats the
     * receiver knows (nobody can transcode here); not at all without an address on the Wi-Fi. Like a server, the phone can
     * be excluded if the receiver can't reach it.
     */
    private fun fromPhone(uri: Uri, source: SpokenCastSource): CastMedia? {
        if (PhoneCastServer.SOURCE_ID in excluded) return null
        val mimeType = CastFormats.playableMimeType(source.mimeType) ?: return null
        val url = phone.fileUrl(uri, mimeType) ?: return null
        return CastMedia(
            url, mimeType, source.coverUrl ?: source.bookId?.let(phone::bookCoverUrl), PhoneCastServer.SOURCE_ID, viaPhone = true,
        )
    }

    /**
     * A book of WebDAV share [share]: the phone relays the file with the share's sign-in and serves the cover, as for songs of a
     * share (Chromecast stage 2). Only formats the receiver knows. Excluded with the phone (the receiver can't reach it) and
     * on its own as [share]: a share the phone can't reach doesn't take the phone's other files along.
     */
    private fun relayed(url: Uri, source: SpokenCastSource, share: String): CastMedia? {
        if (PhoneCastServer.SOURCE_ID in excluded || share in excluded) return null
        // A share passes on whatever type its server names (`audio/x-m4b`); then the file extension decides, as for feeds.
        val mimeType = CastFormats.playableMimeType(source.mimeType)
            ?: CastFormats.playableMimeType(guessMimeType(url.lastPathSegment))
            ?: return null
        val streamUrl = phone.relayUrl(url, mimeType) ?: return null
        return CastMedia(streamUrl, mimeType, source.bookId?.let(phone::bookCoverUrl), share, viaPhone = true)
    }

    /** Feeds often omit the type or get it wrong (`audio/x-m4b`); then the file extension decides. */
    private fun guessMimeType(fileName: String?): String = when (fileName?.substringAfterLast('.', "")?.lowercase()) {
        "m4a", "m4b", "mp4", "aac" -> "audio/mp4"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/mpeg"
    }

    /**
     * At the start of every session: servers or passwords may have changed since the last one, and the receiver may be another
     * ([receiverModel]: its model name).
     */
    fun startSession(receiverModel: String?) {
        this.receiverModel = receiverModel
        transcodeOgg = breaksOffOgg(receiverModel) || oggModels.contains(receiverModel)
        generation.incrementAndGet()
        entries.clear()
        excluded.clear()
        serverKeys = null
    }

    private companion object {
        const val TAG = "CastMediaCache"
    }
}

/**
 * Whether the receiver [modelName] breaks off Ogg files (Opus, Vorbis) about 5 s before their end with a decoding error and goes on
 * with the next title: measured on a "Google Home" on 2026-12-29, whatever the file's encoder and tags; the same Opus audio in WebM
 * or MP4 and MP3 play to the end there, and a "Google Home Mini" plays Ogg to the end as well. A group doesn't say which speakers
 * belong to it, so it counts as affected. A model missing here is noticed at the first Ogg title it breaks off ([BreakOffWatch]).
 */
internal fun breaksOffOgg(modelName: String?): Boolean = modelName?.trim()?.lowercase() in setOf("google home", "google cast group")
