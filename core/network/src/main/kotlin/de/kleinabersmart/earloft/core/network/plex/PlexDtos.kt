package de.kleinabersmart.earloft.core.network.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// --- plex.tv ---

/** `POST plex.tv/api/v2/pins`, `GET …/pins/{id}`: [authToken] is set once the user has confirmed the code. */
@Serializable
data class PlexPin(
    val id: Long,
    val code: String,
    val authToken: String? = null,
    val expiresIn: Int? = null,
) {
    override fun toString() = "PlexPin($id, signedIn=${authToken != null})"
}

/** `GET plex.tv/api/v2/user`. */
@Serializable
data class PlexUser(
    val username: String? = null,
    val title: String? = null,
)

/** One device of the account (`GET clients.plex.tv/api/v2/resources`); servers have `server` in [provides]. */
@Serializable
data class PlexResource(
    val name: String = "",
    val provides: String = "",
    val clientIdentifier: String = "",
    val owned: Boolean = false,
    val accessToken: String? = null,
    val productVersion: String? = null,
    val connections: List<PlexConnection> = emptyList(),
) {
    val isServer: Boolean get() = "server" in provides.split(',').map { it.trim() }

    override fun toString() = "PlexResource($name, $clientIdentifier)"
}

/** An address of a server: on the home network ([local]), from outside, or through Plex' relay ([relay]). */
@Serializable
data class PlexConnection(
    val protocol: String = "",
    val address: String = "",
    val port: Int = 0,
    val uri: String = "",
    val local: Boolean = false,
    val relay: Boolean = false,
    @SerialName("IPv6") val ipv6: Boolean = false,
)

// --- Plex Media Server ---

/** Every server answer is wrapped in a `MediaContainer`. */
@Serializable
data class PlexEnvelope(@SerialName("MediaContainer") val container: PlexContainer = PlexContainer())

@Serializable
data class PlexContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    val machineIdentifier: String? = null,
    val version: String? = null,
    val friendlyName: String? = null,
    @SerialName("Directory") val directories: List<PlexDirectory> = emptyList(),
    @SerialName("Metadata") val metadata: List<PlexMetadata> = emptyList(),
    @SerialName("Setting") val settings: List<PlexSetting> = emptyList(),
)

/** A library setting (`/library/sections/<id>/prefs`); [value] as text, also for flags (`"true"`). */
@Serializable
data class PlexSetting(
    val id: String = "",
    val value: String? = null,
)

/** A library (`/library/sections`); music libraries have [type] `artist`. */
@Serializable
data class PlexDirectory(
    val key: String = "",
    val type: String? = null,
    val title: String? = null,
)

/**
 * A track (`type` `track`), album, artist or playlist. Track: [parentRatingKey] = album, [grandparentRatingKey] = album artist,
 * [originalTitle] = the track's own artist if it differs (e.g. "A feat. B").
 */
@Serializable
data class PlexMetadata(
    val ratingKey: String = "",
    val type: String? = null,
    val title: String? = null,
    val originalTitle: String? = null,
    val parentRatingKey: String? = null,
    val parentTitle: String? = null,
    val grandparentRatingKey: String? = null,
    val grandparentTitle: String? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val year: Int? = null,
    val parentYear: Int? = null,
    val duration: Long? = null,
    val addedAt: Long? = null,
    val updatedAt: Long? = null,
    val thumb: String? = null,
    val parentThumb: String? = null,
    val userRating: Float? = null,
    val lastRatedAt: Long? = null,
    val smart: Boolean = false,
    val playlistType: String? = null,
    val leafCount: Int? = null,
    val playlistItemID: Long? = null,
    @SerialName("Media") val media: List<PlexMedia> = emptyList(),
    @SerialName("Genre") val genres: List<PlexTag> = emptyList(),
)

@Serializable
data class PlexMedia(
    val id: Long = 0,
    val container: String? = null,
    val audioCodec: String? = null,
    val bitrate: Int? = null,
    @SerialName("Part") val parts: List<PlexPart> = emptyList(),
)

/** The file; streamed via `/library/parts/{id}/file.{ext}`. */
@Serializable
data class PlexPart(
    val id: Long = 0,
    val key: String? = null,
    val size: Long? = null,
    val container: String? = null,
    @SerialName("Stream") val streams: List<PlexStream> = emptyList(),
)

/** [streamType] 2 = audio, 4 = lyrics (only in the detail of a single track). */
@Serializable
data class PlexStream(
    val streamType: Int? = null,
    val key: String? = null,
    val codec: String? = null,
)

@Serializable
data class PlexTag(val tag: String = "")
