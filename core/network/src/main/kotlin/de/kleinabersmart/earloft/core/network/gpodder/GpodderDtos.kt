package de.kleinabersmart.earloft.core.network.gpodder

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** A device of the account (gpodder API v2 only). */
@Serializable
data class GpDevice(
    val id: String,
    val caption: String = "",
    val type: String = "",
    val subscriptions: Int = 0,
)

/** A subscribed podcast with what the server knows about it (gpodder.net). */
@Serializable
data class GpPodcast(
    val url: String,
    val title: String = "",
    val author: String = "",
)

/** Subscriptions added and removed since `since`; [timestamp] is the `since` for the next call. */
@Serializable
data class GpSubscriptionChanges(
    val add: List<String> = emptyList(),
    val remove: List<String> = emptyList(),
    val timestamp: Long = 0,
)

@Serializable
internal data class GpSubscriptionUpload(val add: List<String>, val remove: List<String>)

/**
 * Answer to an upload. [updateUrls]: addresses the server cleaned up (old → new); the gpodder API v2 sends them, Nextcloud doesn't,
 * oPodSync always sends an empty list.
 */
@Serializable
data class GpUploadResult(
    val timestamp: Long = 0,
    @SerialName("update_urls") val updateUrls: List<List<String>> = emptyList(),
)

/**
 * An episode action. [episode] is the address of the audio file, [guid] the episode's guid (stored by Nextcloud and oPodSync,
 * dropped by gpodder.net). [action] in lower case (Nextcloud answers in upper case; [GpodderApi] normalizes it). [timestamp]
 * in UTC; positions in seconds, only for [PLAY].
 */
@Serializable
data class GpEpisodeAction(
    val podcast: String,
    val episode: String,
    val action: String,
    val guid: String? = null,
    val timestamp: String? = null,
    val started: Int? = null,
    val position: Int? = null,
    val total: Int? = null,
    val device: String? = null,
) {
    /** [timestamp] in ms; `null` if missing or unreadable. */
    val timestampMs: Long? get() = timestamp?.let(::parseGpodderTime)

    companion object {
        const val PLAY = "play"
        const val NEW = "new"
        const val DOWNLOAD = "download"
        const val DELETE = "delete"

        /** The time as the servers expect it: UTC without zone (`2009-12-12T09:00:00`). */
        fun formatTime(epochMs: Long): String =
            LocalDateTime.ofEpochSecond(epochMs / 1000, 0, ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
    }
}

/** Episode actions since `since`; [timestamp] is the `since` for the next call (seconds). */
@Serializable
data class GpEpisodeActions(
    val actions: List<GpEpisodeAction> = emptyList(),
    val timestamp: Long = 0,
)

/**
 * Reads the times of the servers: ISO 8601 with `Z` (gpodder.net), with an offset (`+00:00`, Nextcloud) or without a zone (= UTC,
 * as clients send it). `null` if unreadable.
 */
fun parseGpodderTime(text: String): Long? {
    val trimmed = text.trim()
    return try {
        OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        try {
            LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: DateTimeParseException) {
            trimmed.toLongOrNull()?.let { Instant.ofEpochSecond(it).toEpochMilli() }
        }
    }
}
