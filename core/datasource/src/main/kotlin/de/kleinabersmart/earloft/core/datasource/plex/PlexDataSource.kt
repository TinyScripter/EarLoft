package de.kleinabersmart.earloft.core.datasource.plex

import android.content.Context
import android.graphics.Bitmap
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.datasource.ExternalPlayback
import de.kleinabersmart.earloft.core.datasource.ExternalStream
import de.kleinabersmart.earloft.core.datasource.IncompleteScanException
import de.kleinabersmart.earloft.core.datasource.MusicDataSource
import de.kleinabersmart.earloft.core.datasource.PlaybackLocation
import de.kleinabersmart.earloft.core.datasource.RawTrack
import de.kleinabersmart.earloft.core.datasource.RemoteLibraryActions
import de.kleinabersmart.earloft.core.datasource.RemoteLyrics
import de.kleinabersmart.earloft.core.datasource.RemotePlaylist
import de.kleinabersmart.earloft.core.datasource.RemotePlaylistInfo
import de.kleinabersmart.earloft.core.datasource.RemoteQuickSync
import de.kleinabersmart.earloft.core.datasource.RemoteStarred
import de.kleinabersmart.earloft.core.datasource.RemoteTranscoding
import de.kleinabersmart.earloft.core.datasource.SourceBatch
import de.kleinabersmart.earloft.core.datasource.decodeSampled
import de.kleinabersmart.earloft.core.datasource.local.FallbackNames
import de.kleinabersmart.earloft.core.model.FavoriteKind
import de.kleinabersmart.earloft.core.model.LrcParser
import de.kleinabersmart.earloft.core.model.Lyrics
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.network.forAccount
import de.kleinabersmart.earloft.core.network.plex.NotPlexException
import de.kleinabersmart.earloft.core.network.plex.PlexApi
import de.kleinabersmart.earloft.core.network.plex.PlexDirectory
import de.kleinabersmart.earloft.core.network.plex.PlexMetadata
import de.kleinabersmart.earloft.core.network.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A Plex Media Server (concept 16); only its music libraries, all of them (E10). Plays are counted with `/:/scrobble` both live and
 * later: Plex only counts its timeline when the reports come in real time (spike, `datasource_webdav_plex.md` 4.10), so there is no
 * [de.kleinabersmart.earloft.core.datasource.RemotePlaybackReporting]. No mix either: `nearest` needs Plex Pass.
 */
class PlexDataSource internal constructor(
    val server: PlexServer,
    override val displayName: String,
    private val api: PlexApi,
    private val names: FallbackNames,
) : MusicDataSource, RemoteLibraryActions, RemoteLyrics, RemoteQuickSync, ExternalPlayback, RemoteTranscoding {

    override val sourceId: String get() = server.sourceId
    override val type: SourceType = SourceType.PLEX

    /** Playlist → `updatedAt` and its entries; Plex changes `updatedAt` with every change, including reordering (measured). */
    private val playlistItems = ConcurrentHashMap<String, Pair<Long, List<String>>>()

    /**
     * Whether a music library replaces the files' tags with Plex' online data ("Prefer local metadata" off): album title, year and
     * album artist then differ from the files, and the songs don't merge with the same files from other sources. `false` if no
     * setting is readable (shared servers, offline).
     */
    suspend fun replacesTags(): Boolean =
        try {
            api.musicSections(server).any { api.prefersLocalMetadata(server, it.key) == false }
        } catch (_: IOException) {
            false
        }

    /**
     * Library by library: first the albums (date added, genres), then the tracks in pages up to the reported total. Errors abort the
     * scan so the sync deletes nothing.
     */
    override fun fullScan(): Flow<SourceBatch> = flow {
        api.musicSections(server).forEach { section ->
            val albums = albums(section)
            // If the library shifted along the way (scan or deletion on the server), start over once.
            if (!scanTracks(section, albums) && !scanTracks(section, albums)) {
                throw IncompleteScanException(section.title ?: section.key, "${section.title} changed during the sync")
            }
        }
    }

    private suspend fun albums(section: PlexDirectory): Map<String, PlexAlbumInfo> {
        val albums = HashMap<String, PlexAlbumInfo>()
        var start = 0
        while (true) {
            val page = api.albums(server, section.key, start, PAGE_SIZE)
            page.metadata.forEach { albums[it.ratingKey] = PlexTrackMapper.albumInfo(it) }
            start += page.metadata.size
            val total = page.totalSize ?: return albums
            // Missing album details only cost the date added and the album genres; the tracks still come.
            if (start >= total || page.metadata.isEmpty()) return albums
        }
    }

    /**
     * As with Jellyfin: from the second page on, each request starts one track earlier, which must be the last one of the previous
     * page; otherwise something was dropped before the offset and a track would be missing. @return `false` on a shift.
     */
    private suspend fun FlowCollector<SourceBatch>.scanTracks(section: PlexDirectory, albums: Map<String, PlexAlbumInfo>): Boolean {
        var start = 0
        var lastId: String? = null
        while (true) {
            val overlap = if (lastId == null) 0 else 1
            val result = api.tracks(server, section.key, start - overlap, PAGE_SIZE + overlap)
            if (lastId != null && result.metadata.firstOrNull()?.ratingKey != lastId) return false
            val page = result.metadata.drop(overlap)
            val tracks = page.mapNotNull { PlexTrackMapper.map(it, albums[it.parentRatingKey], names) }
            if (tracks.isNotEmpty()) emit(SourceBatch(tracks))
            start += page.size
            lastId = page.lastOrNull()?.ratingKey ?: lastId
            val total = result.totalSize ?: if (page.size < PAGE_SIZE) return true else continue
            if (start >= total) return true
            if (page.isEmpty()) throw IncompleteScanException(section.title ?: section.key, "Plex delivered only $start of $total tracks")
        }
    }

    /** Tracks of the albums that came to Plex after [since], newest album first; per library up to the first older album. */
    override suspend fun tracksAddedSince(since: Long): List<RawTrack> {
        val tracks = mutableListOf<RawTrack>()
        api.musicSections(server).forEach { section ->
            val fresh = mutableListOf<PlexMetadata>()
            var start = 0
            while (fresh.size < MAX_NEW_ALBUMS) {
                val page = api.newestAlbums(server, section.key, start, NEWEST_PAGE_SIZE).metadata
                // Without a timestamp, better to load (the merge detects unchanged items).
                val newer = page.takeWhile { album -> album.addedAt?.let { it * MS_PER_SECOND > since } ?: true }
                fresh += newer
                if (newer.size < page.size || page.size < NEWEST_PAGE_SIZE) break
                start += page.size
            }
            if (fresh.isEmpty()) return@forEach
            val albums = fresh.associate { it.ratingKey to PlexTrackMapper.albumInfo(it) }
            api.tracksOfAlbums(server, section.key, albums.keys.toList())
                .mapNotNullTo(tracks) { PlexTrackMapper.map(it, albums[it.parentRatingKey], names) }
        }
        return tracks
    }

    override suspend fun starred(): RemoteStarred {
        val songs = HashMap<String, Long>()
        val albums = HashMap<String, Long>()
        val artists = HashMap<String, Long>()
        api.musicSections(server).forEach { section ->
            api.favorites(server, section.key, PlexApi.TYPE_TRACK).forEach { item ->
                PlexIds.of(item)?.let { songs[it] = PlexTrackMapper.starredAt(item) ?: 0L }
            }
            api.favorites(server, section.key, PlexApi.TYPE_ALBUM).forEach { albums[it.ratingKey] = PlexTrackMapper.starredAt(it) ?: 0L }
            api.favorites(server, section.key, PlexApi.TYPE_ARTIST).forEach { artists[it.ratingKey] = PlexTrackMapper.starredAt(it) ?: 0L }
        }
        return RemoteStarred(songs, albums, artists)
    }

    override suspend fun resolvePlayback(remoteId: String): PlaybackLocation =
        PlaybackLocation.Remote(
            uri = api.streamUrl(server, partId(remoteId)).forAccount(sourceId).toString().toUri(),
            cacheKey = "$sourceId:$remoteId",
        )

    /** The relay answers the original file with 500 (measured 2026-12-07); transcoded streams pass. */
    override val onlyTranscoded: Boolean get() = server.relay

    override fun transcodedPlayback(remoteId: String, codec: String, maxKbps: Int): PlaybackLocation.Remote =
        PlaybackLocation.Remote(
            uri = api.transcodeUrl(server, PlexIds.ratingKey(remoteId), codec, maxKbps).forAccount(sourceId).toString().toUri(),
            cacheKey = "$sourceId:$remoteId:$codec-$maxKbps",
        )

    override fun externalStreamUrl(remoteId: String): String =
        api.withToken(server, api.streamUrl(server, partId(remoteId))).toString()

    /**
     * Always the same session for a song: Plex answers 400 when the song it converted last is requested again under another one
     * (measured 2026-12-29), and a receiver can't send the decision that would lift this. So casting a song twice failed.
     * A converted song never has a length or byte ranges, however often it is fetched.
     */
    override fun externalMp3Stream(remoteId: String, maxKbps: Int): ExternalStream {
        val ratingKey = PlexIds.ratingKey(remoteId)
        val session = UUID.nameUUIDFromBytes("cast:$sourceId:$ratingKey".toByteArray()).toString()
        return ExternalStream(
            api.withToken(server, api.transcodeUrl(server, ratingKey, "mp3", maxKbps, session)).toString(),
            "audio/mpeg",
            reloadable = false,
        )
    }

    /** Plex only scales images with the token; the receiver gets it in the URL like the stream. */
    override fun externalCoverUrl(coverRemoteId: String, sizePx: Int): String =
        api.withToken(server, api.imageUrl(server, coverPath(coverRemoteId), sizePx)).toString()

    override suspend fun loadArtwork(remoteId: String, sizePx: Int): Bitmap? {
        val bytes = api.image(server, coverPath(remoteId), sizePx) ?: return null
        return withContext(Dispatchers.Default) { decodeSampled(bytes, sizePx) }
    }

    /** Songs, albums and artists are rated with the same call. */
    override suspend fun setFavorite(remoteId: String, favorite: Boolean, kind: FavoriteKind) =
        api.setFavorite(server, PlexIds.ratingKey(remoteId), favorite)

    /** Plex takes no timestamp: a play submitted later counts with the server's time. */
    override suspend fun scrobble(remoteId: String, playedAt: Long) = api.scrobble(server, PlexIds.ratingKey(remoteId))

    /** Smart playlists are left out: their entries come from rules, not from the user (like `CanEdit` with Jellyfin). */
    override suspend fun playlists(): List<RemotePlaylistInfo> =
        api.playlists(server)
            .filter { !it.smart && (it.playlistType == null || it.playlistType == "audio") }
            .map { RemotePlaylistInfo(it.ratingKey, it.title.orEmpty(), changedAt(it)) }

    override suspend fun playlist(remoteId: String): RemotePlaylist {
        val playlist = api.playlist(server, remoteId) ?: throw IOException("Playlist $remoteId is gone")
        val updatedAt = playlist.updatedAt
        val ids = playlistItems[remoteId]?.takeIf { updatedAt != null && it.first == updatedAt }?.second
            ?: api.playlistItems(server, remoteId).mapNotNull(PlexIds::of).also { ids ->
                if (updatedAt != null) playlistItems[remoteId] = updatedAt to ids
            }
        return RemotePlaylist(RemotePlaylistInfo(remoteId, playlist.title.orEmpty(), changedAt(playlist)), ids)
    }

    override suspend fun createPlaylist(name: String, songRemoteIds: List<String>): RemotePlaylistInfo {
        val created = api.createPlaylist(server, name, songRemoteIds.map(PlexIds::ratingKey))
        // Don't read back: if that failed, the next attempt would create a second playlist. If the server differs (Plex drops
        // duplicates), the next sync fetches its state.
        return RemotePlaylistInfo(created.ratingKey, name, changedAt(created))
    }

    /**
     * The common beginning stays; the rest is removed and appended again. Few entries go one by one, many by emptying the playlist
     * (one request instead of one per entry).
     */
    override suspend fun replacePlaylist(current: RemotePlaylist, name: String, songRemoteIds: List<String>): RemotePlaylistInfo {
        val playlistId = current.info.remoteId
        playlistItems.remove(playlistId)
        val existing = api.playlistItems(server, playlistId)
        val target = songRemoteIds.map(PlexIds::ratingKey)
        var kept = existing.zip(target).takeWhile { (item, key) -> item.ratingKey == key }.size
        val surplus = existing.drop(kept)
        if (surplus.size > REMOVE_ONE_BY_ONE_MAX) {
            api.clearPlaylist(server, playlistId)
            kept = 0
        } else {
            surplus.asReversed().forEach { item -> item.playlistItemID?.let { api.removeFromPlaylist(server, playlistId, it) } }
        }
        if (target.size > kept) api.addToPlaylist(server, playlistId, target.drop(kept))
        if (name != current.info.name) api.renamePlaylist(server, playlistId, name)
        return playlist(playlistId).info
    }

    override suspend fun deletePlaylist(remoteId: String) {
        playlistItems.remove(remoteId)
        api.deletePlaylist(server, remoteId)
    }

    /** From an `.lrc` next to the file or embedded in it (Plex' local media agent); LyricFind only with Plex Pass. */
    override suspend fun lyrics(remoteId: String, artist: String, title: String): Lyrics {
        val item = api.metadata(server, PlexIds.ratingKey(remoteId)) ?: return Lyrics.None
        val stream = item.media.flatMap { it.parts }.flatMap { it.streams }.firstOrNull { it.streamType == STREAM_LYRICS && it.key != null }
            ?: return Lyrics.None
        return api.lyricsText(server, stream.key!!)?.let(LrcParser::parse) ?: Lyrics.None
    }

    private fun partId(remoteId: String): String =
        PlexIds.partId(remoteId) ?: throw NotPlexException("Not a Plex track ID: $remoteId")

    /** Cover IDs are the image paths (`/library/metadata/<id>/thumb/<time>`); an item ID alone means its image. */
    private fun coverPath(coverRemoteId: String): String = when {
        coverRemoteId.startsWith("/") -> coverRemoteId
        else -> "/library/metadata/${PlexIds.ratingKey(coverRemoteId)}/thumb"
    }

    /** `updatedAt` in ms; without it a hash over name and size, which at least notices most changes. */
    private fun changedAt(playlist: PlexMetadata): Long =
        playlist.updatedAt?.times(MS_PER_SECOND) ?: hash("${playlist.title}\u0000${playlist.leafCount}")

    private fun hash(text: String): Long =
        ByteBuffer.wrap(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))).long

    internal companion object {
        const val PAGE_SIZE = 500
        const val NEWEST_PAGE_SIZE = 50
        const val MAX_NEW_ALBUMS = 200
        const val REMOVE_ONE_BY_ONE_MAX = 20
        const val STREAM_LYRICS = 4
        private const val MS_PER_SECOND = 1000L
    }
}

@Singleton
class PlexDataSourceFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val api: PlexApi,
) {
    fun create(server: PlexServer, displayName: String): PlexDataSource =
        PlexDataSource(server, displayName, api, FallbackNames.from(context))
}
