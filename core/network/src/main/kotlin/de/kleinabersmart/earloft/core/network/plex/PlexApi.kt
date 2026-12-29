package de.kleinabersmart.earloft.core.network.plex

import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.await
import de.kleinabersmart.earloft.core.network.notStored
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The response didn't come from a Plex Media Server (wrong address, another server, error page). */
class NotPlexException(message: String, cause: Throwable? = null) : UnexpectedResponseException(message, cause)

/**
 * The plex.tv sign-in and the Plex Media Server calls for music (concept 16, measured in the spike, `datasource_webdav_plex.md` 4.10).
 * Errors come as HTTP status ([HttpStatusException], 401 = token invalid). The token is set by [PlexAuthInterceptor] (server)
 * or here per request (plex.tv); URLs only contain it for cast.
 */
@Singleton
class PlexApi @Inject constructor(
    private val client: OkHttpClient,
    private val clientInfo: PlexClientInfo,
) {
    // --- plex.tv ---

    /** A short code (4 characters, 15 min): the user confirms it in the browser or types it in at plex.tv/link. */
    suspend fun createPin(clientId: String): PlexPin =
        decode(execute(plexTv(PLEX_TV.newBuilder().addPathSegments("api/v2/pins").build(), clientId).post(EMPTY_BODY).build()), "pins")

    /** [PlexPin.authToken] is set once the user has confirmed; 404 once the code has expired. */
    suspend fun pin(clientId: String, pinId: Long): PlexPin =
        decode(execute(plexTv(PLEX_TV.newBuilder().addPathSegments("api/v2/pins/$pinId").build(), clientId).build()), "pins")

    /** Page on which the user signs in and confirms [code] for this app. */
    fun signInUrl(clientId: String, code: String): String =
        "https://app.plex.tv/auth#?clientID=${encode(clientId)}&code=${encode(code)}" +
            "&context%5Bdevice%5D%5Bproduct%5D=${encode(clientInfo.product)}"

    suspend fun user(clientId: String, accountToken: String): PlexUser =
        decode(execute(plexTv(PLEX_TV.newBuilder().addPathSegments("api/v2/user").build(), clientId, accountToken).build()), "user")

    /** The servers the account may use (own and shared), each with its token and its addresses. */
    suspend fun servers(clientId: String, accountToken: String): List<PlexResource> {
        val url = PLEX_CLIENTS.newBuilder().addPathSegments("api/v2/resources")
            .addQueryParameter("includeHttps", "1")
            .addQueryParameter("includeRelay", "1")
            .build()
        val text = execute(plexTv(url, clientId, accountToken).build())
        return decode(ListSerializer(PlexResource.serializer()), text, "resources").filter { it.isServer }
    }

    private fun plexTv(url: HttpUrl, clientId: String, token: String? = null): Request.Builder =
        clientInfo.applyTo(Request.Builder().url(url), clientId)
            .header("Accept", JSON_TYPE)
            .apply { if (token != null) header(PlexAuthInterceptor.TOKEN, token) }

    // --- Server ---

    /** Without a token: is there a Plex Media Server at [baseUrl]? [timeoutMs] for probing several addresses quickly. */
    suspend fun identity(baseUrl: HttpUrl, timeoutMs: Long? = null): PlexContainer {
        val using = if (timeoutMs == null) client else client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val request = Request.Builder().url(baseUrl.newBuilder().addPathSegment("identity").build()).header("Accept", JSON_TYPE).build()
        val identity = decode<PlexEnvelope>(execute(request, using), "identity").container
        if (identity.machineIdentifier.isNullOrBlank()) throw NotPlexException("No Plex server at ${baseUrl.host}")
        return identity
    }

    /** Checks the token at the server; the answer names the server ([PlexContainer.friendlyName]) and its version. */
    suspend fun serverInfo(server: PlexServer): PlexContainer = get<PlexEnvelope>(server, server.baseUrl).container

    /** The music libraries (`type=artist`); others (movies, photos) are left out. */
    suspend fun musicSections(server: PlexServer): List<PlexDirectory> =
        get<PlexEnvelope>(server, server.endpoint("library/sections").build()).container.directories.filter { it.type == "artist" }

    /**
     * Whether the library [sectionId] keeps the files' tags ("Prefer local metadata", `respectTags`). Without it Plex replaces album
     * title, year and album artist with its online data. Only the server's owner may read the settings.
     */
    suspend fun prefersLocalMetadata(server: PlexServer, sectionId: String): Boolean? =
        get<PlexEnvelope>(server, server.endpoint("library/sections/$sectionId/prefs").build())
            .container.settings.firstOrNull { it.id == "respectTags" }?.value?.let { it == "true" || it == "1" }

    /** One page of albums in the order of their creation in Plex. */
    suspend fun albums(server: PlexServer, sectionId: String, start: Int, size: Int): PlexContainer =
        page(server, sectionId, TYPE_ALBUM, start, size) { addQueryParameter("sort", "id") }

    /**
     * One page of tracks in the order of their creation in Plex (`sort=id`): new ones come at the end and don't shift the pages
     * of a running sync. Not by `addedAt`: for tracks that is the file's date (measured), so a new track could land anywhere.
     */
    suspend fun tracks(server: PlexServer, sectionId: String, start: Int, size: Int): PlexContainer =
        page(server, sectionId, TYPE_TRACK, start, size) { addQueryParameter("sort", "id") }

    /** Newest albums first (quick sync); for albums `addedAt` is the time they came to Plex. */
    suspend fun newestAlbums(server: PlexServer, sectionId: String, start: Int, size: Int): PlexContainer =
        page(server, sectionId, TYPE_ALBUM, start, size) { addQueryParameter("sort", "addedAt:desc") }

    /** All tracks of the albums [albumIds]. */
    suspend fun tracksOfAlbums(server: PlexServer, sectionId: String, albumIds: List<String>): List<PlexMetadata> =
        albumIds.chunked(IDS_PER_REQUEST).flatMap { chunk ->
            get<PlexEnvelope>(server, sectionUrl(server, sectionId, TYPE_TRACK).addQueryParameter("album.id", chunk.joinToString(",")).build())
                .container.metadata
        }

    /** Tracks ([TYPE_TRACK]), albums ([TYPE_ALBUM]) or artists ([TYPE_ARTIST]) rated with five stars (= favorites, E8). */
    suspend fun favorites(server: PlexServer, sectionId: String, type: Int): List<PlexMetadata> =
        get<PlexEnvelope>(server, sectionUrl(server, sectionId, type).addQueryParameter("userRating", FAVORITE_RATING.toString()).build())
            .container.metadata

    /** A single item with all details (lyrics streams); `null` if the server doesn't know it (anymore). */
    suspend fun metadata(server: PlexServer, ratingKey: String): PlexMetadata? =
        try {
            get<PlexEnvelope>(server, server.endpoint("library/metadata/$ratingKey").build()).container.metadata.firstOrNull()
        } catch (e: HttpStatusException) {
            if (e.status == 404) null else throw e
        }

    private suspend fun page(
        server: PlexServer,
        sectionId: String,
        type: Int,
        start: Int,
        size: Int,
        configure: HttpUrl.Builder.() -> Unit,
    ): PlexContainer {
        val url = sectionUrl(server, sectionId, type).apply(configure)
            .addQueryParameter("X-Plex-Container-Start", start.toString())
            .addQueryParameter("X-Plex-Container-Size", size.toString())
            .build()
        return get<PlexEnvelope>(server, url).container
    }

    private fun sectionUrl(server: PlexServer, sectionId: String, type: Int): HttpUrl.Builder =
        server.endpoint("library/sections/$sectionId/all").addQueryParameter("type", type.toString())

    /**
     * The original file; supports `Range`. The name after the part ID doesn't matter to the server. Not via the relay, which
     * answers it with 500 (measured 2026-12-07, any form of the path): there only [transcodeUrl] works.
     */
    fun streamUrl(server: PlexServer, partId: String): HttpUrl = server.endpoint("library/parts/$partId/file").build()

    /**
     * Converted by the server (Opus in Ogg or MP3); [maxKbps] in kbit/s. The profile must be in the URL (without it Plex answers
     * 400); then a cast receiver can fetch it alone. Our own client sends the decision first ([PlexTranscodeInterceptor]).
     * The size isn't known in advance, and the answer doesn't support `Range`. A new session per URL, so two conversions of the
     * same track (player and download) don't take each other's place; [session] sets a fixed one.
     */
    fun transcodeUrl(
        server: PlexServer,
        ratingKey: String,
        codec: String,
        maxKbps: Int,
        session: String = UUID.randomUUID().toString(),
    ): HttpUrl {
        val (container, extension) = when (codec.lowercase()) {
            "mp3" -> "mp3" to "mp3"
            else -> "ogg" to "ogg"
        }
        val audioCodec = if (container == "mp3") "mp3" else "opus"
        return server.endpoint("music/:/transcode/universal/start.$extension")
            .addQueryParameter("path", "/library/metadata/$ratingKey")
            .addQueryParameter("mediaIndex", "0")
            .addQueryParameter("partIndex", "0")
            .addQueryParameter("protocol", "http")
            .addQueryParameter("directPlay", "0")
            .addQueryParameter("directStream", "0")
            .addQueryParameter("directStreamAudio", "0")
            .addQueryParameter("musicBitrate", maxKbps.toString())
            .addQueryParameter("transcodeSessionId", session)
            .addQueryParameter("X-Plex-Session-Identifier", session)
            .addQueryParameter("X-Plex-Client-Profile-Name", "Generic")
            .addQueryParameter(
                "X-Plex-Client-Profile-Extra",
                "add-transcode-target(type=musicProfile&context=streaming&protocol=http&container=$container&audioCodec=$audioCodec)",
            )
            .build()
    }

    /** [thumb] e.g. `/library/metadata/1210/thumb/1796638380`; the server scales it down. Only with a token. */
    fun imageUrl(server: PlexServer, thumb: String, sizePx: Int): HttpUrl =
        server.endpoint("photo/:/transcode")
            .addQueryParameter("width", sizePx.toString())
            .addQueryParameter("height", sizePx.toString())
            .addQueryParameter("minSize", "1")
            .addQueryParameter("upscale", "1")
            .addQueryParameter("url", thumb)
            .build()

    /** `null` if the item has no image. */
    suspend fun image(server: PlexServer, thumb: String, sizePx: Int): ByteArray? = withContext(Dispatchers.IO) {
        client.newCall(request(server, imageUrl(server, thumb, sizePx)).build()).await().use { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw HttpStatusException(response.code)
                response.header("Content-Type")?.startsWith("image/") != true -> null
                else -> response.body.bytes()
            }
        }
    }

    /** Favorite = five stars (`rating=10`), removing deletes the rating (`-1`); for tracks, albums and artists. */
    suspend fun setFavorite(server: PlexServer, ratingKey: String, favorite: Boolean) {
        val url = server.endpoint(":/rate")
            .addQueryParameter("key", ratingKey)
            .addQueryParameter("identifier", LIBRARY_IDENTIFIER)
            .addQueryParameter("rating", if (favorite) FAVORITE_RATING.toString() else "-1")
            .build()
        execute(request(server, url).put(EMPTY_BODY).build())
    }

    /** Counts a play (`viewCount`, "last played" with the server's time; Plex takes no timestamp). */
    suspend fun scrobble(server: PlexServer, ratingKey: String) {
        val url = server.endpoint(":/scrobble")
            .addQueryParameter("key", ratingKey)
            .addQueryParameter("identifier", LIBRARY_IDENTIFIER)
            .build()
        execute(request(server, url).put(EMPTY_BODY).build())
    }

    /** The account's music playlists, including smart ones ([PlexMetadata.smart]). */
    suspend fun playlists(server: PlexServer): List<PlexMetadata> =
        get<PlexEnvelope>(server, server.endpoint("playlists").addQueryParameter("playlistType", "audio").build()).container.metadata

    /** `null` if the playlist doesn't exist (anymore). */
    suspend fun playlist(server: PlexServer, playlistId: String): PlexMetadata? = metadataOrNull(server, "playlists/$playlistId")

    /** The tracks in order. */
    suspend fun playlistItems(server: PlexServer, playlistId: String): List<PlexMetadata> =
        get<PlexEnvelope>(server, server.endpoint("playlists/$playlistId/items").build()).container.metadata

    /**
     * Plex keeps the order of [ratingKeys] but drops duplicates. If a later chunk fails, the half-created playlist is deleted again –
     * the next attempt creates it anew. @return the new playlist.
     */
    suspend fun createPlaylist(server: PlexServer, title: String, ratingKeys: List<String>): PlexMetadata {
        val url = server.endpoint("playlists")
            .addQueryParameter("type", "audio")
            .addQueryParameter("smart", "0")
            .addQueryParameter("title", title)
            .addQueryParameter("uri", itemsUri(server, ratingKeys.take(IDS_PER_REQUEST)))
            .build()
        val created = decode<PlexEnvelope>(execute(request(server, url).post(EMPTY_BODY).build()), "playlists").container.metadata.firstOrNull()
            ?: throw NotPlexException("No playlist in the answer")
        try {
            addToPlaylist(server, created.ratingKey, ratingKeys.drop(IDS_PER_REQUEST))
        } catch (e: IOException) {
            try {
                deletePlaylist(server, created.ratingKey)
            } catch (e2: IOException) {
                e.addSuppressed(e2)
            }
            throw e
        }
        return created
    }

    suspend fun addToPlaylist(server: PlexServer, playlistId: String, ratingKeys: List<String>) {
        ratingKeys.chunked(IDS_PER_REQUEST).forEach { chunk ->
            val url = server.endpoint("playlists/$playlistId/items").addQueryParameter("uri", itemsUri(server, chunk)).build()
            execute(request(server, url).put(EMPTY_BODY).build())
        }
    }

    suspend fun removeFromPlaylist(server: PlexServer, playlistId: String, playlistItemId: Long) {
        execute(request(server, server.endpoint("playlists/$playlistId/items/$playlistItemId").build()).delete().build())
    }

    suspend fun clearPlaylist(server: PlexServer, playlistId: String) {
        execute(request(server, server.endpoint("playlists/$playlistId/items").build()).delete().build())
    }

    suspend fun renamePlaylist(server: PlexServer, playlistId: String, title: String) {
        execute(request(server, server.endpoint("playlists/$playlistId").addQueryParameter("title", title).build()).put(EMPTY_BODY).build())
    }

    suspend fun deletePlaylist(server: PlexServer, playlistId: String) {
        execute(request(server, server.endpoint("playlists/$playlistId").build()).delete().build())
    }

    /** The lyrics stream [streamKey] (e.g. `/library/streams/684`) as LRC or plain text; `null` if empty. */
    suspend fun lyricsText(server: PlexServer, streamKey: String): String? {
        // Without `Accept: application/json` the server sends the file itself instead of its lines as JSON.
        val text = execute(request(server, server.endpoint(streamKey).build(), json = false).build())
        return text.removePrefix(BOM).takeIf { it.isNotBlank() }
    }

    /** For receivers outside our OkHttpClient (cast): the token in the URL. Never store or log. */
    fun withToken(server: PlexServer, url: HttpUrl): HttpUrl =
        url.newBuilder().addQueryParameter(PlexAuthInterceptor.TOKEN, server.token).build()

    private fun itemsUri(server: PlexServer, ratingKeys: List<String>): String =
        "server://${server.machineId}/$LIBRARY_IDENTIFIER/library/metadata/${ratingKeys.joinToString(",")}"

    private suspend fun metadataOrNull(server: PlexServer, path: String): PlexMetadata? =
        try {
            get<PlexEnvelope>(server, server.endpoint(path).build()).container.metadata.firstOrNull()
        } catch (e: HttpStatusException) {
            if (e.status == 404) null else throw e
        }

    private suspend inline fun <reified T> get(server: PlexServer, url: HttpUrl): T =
        decode(execute(request(server, url).build()), url.encodedPath)

    private fun request(server: PlexServer, url: HttpUrl, json: Boolean = true): Request.Builder =
        Request.Builder().url(url).tag(PlexServer::class.java, server).apply { if (json) header("Accept", JSON_TYPE) }

    private suspend fun execute(request: Request, using: OkHttpClient = client): String = withContext(Dispatchers.IO) {
        using.newCall(request.notStored()).await().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            response.body.string()
        }
    }

    private inline fun <reified T> decode(text: String, endpoint: String): T = decode(serializer(), text, endpoint)

    private fun <T> decode(serializer: KSerializer<T>, text: String, endpoint: String): T =
        try {
            JSON.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            throw NotPlexException("No Plex response from $endpoint", e)
        } catch (e: IllegalArgumentException) {
            throw NotPlexException("No Plex response from $endpoint", e)
        }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        const val TYPE_ARTIST = 8
        const val TYPE_ALBUM = 9
        const val TYPE_TRACK = 10

        /** Five stars; only these count as favorite (E8), so writing back loses no rating. */
        const val FAVORITE_RATING = 10

        /** IDs per request (query parameters, the URL stays short). */
        internal const val IDS_PER_REQUEST = 200
        internal const val LIBRARY_IDENTIFIER = "com.plexapp.plugins.library"
        private const val JSON_TYPE = "application/json"
        private val BOM = Char(0xFEFF).toString()
        private val PLEX_TV = "https://plex.tv/".toHttpUrl()
        private val PLEX_CLIENTS = "https://clients.plex.tv/".toHttpUrl()
        private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)

        internal val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
            isLenient = true
        }
    }
}
