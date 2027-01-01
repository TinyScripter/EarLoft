package de.kleinabersmart.earloft.core.data.devicesync

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The contents of the records per [SyncKind]. Encoded with all fields in declaration order, so the same state always gives the
 * same text: the ledger compares the text. Fields may be added (with a default); unknown fields of a newer version are skipped.
 * Only what the user decides is in here, not what the feed or a server provides (title, image): that would change on every device
 * at a slightly different time and make states bounce between them.
 */
internal val syncJson = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

internal fun <T> KSerializer<T>.encode(value: T): String = syncJson.encodeToString(this, value)

/** `null` if the text doesn't fit (damaged, or a format this version can't read). */
internal fun <T> KSerializer<T>.decodeOrNull(text: String?): T? =
    text?.let { runCatching { syncJson.decodeFromString(this, it) }.getOrNull() }

/**
 * [SyncKind.FEED]: the address as stored (for subscribing) and the settings of the subscription. [previousUrls] are the addresses
 * the subscription had before a move (oldest first): a device that still holds one of them moves along ([FeedMoves]). They are no
 * state: the ledger doesn't compare them and carries them over when this device writes the record anew, until [FeedMoves.TTL_MS]
 * after [movedAt] (the time of the move, device time of the device that moved).
 * [addressOnly]: nothing but the address is known (a subscription from gpodder): a device subscribing it keeps what subscribing gives
 * it there instead of these defaults (review6 X21). A record of gpodder that builds on a state of another device keeps its settings
 * (XN10). Not compared either.
 */
@Serializable
data class FeedPayload(
    val url: String,
    val archived: Boolean = false,
    val autoDownload: Boolean = false,
    val autoDownloadCount: Int? = null,
    val newestFirst: Boolean = false,
    val continuous: Boolean = true,
    val notifyNew: Boolean = true,
    val keepUpdated: Boolean = true,
    val speed: Float? = null,
    val skipSilence: Boolean? = null,
    val volumeBoostDb: Int? = null,
    val skipIntroS: Int = 0,
    val skipOutroS: Int = 0,
    val episodeFilter: String = "ALL",
    val listOldestFirst: Boolean = false,
    val queueMode: String = "ALL_NEW",
    val keepEpisodes: Int = 0,
    /** The user's own title of the subscription; `null` = the feed's (that one is no state: it comes with the feed). */
    val customTitle: String? = null,
    /**
     * The user's tags of the subscription (sorted, `FeedTags`); `null` = not known: a device of an older version sends none, and its
     * changes of other settings must not remove the tags here.
     */
    val tags: List<String>? = null,
    /**
     * From when on an episode counts as new (`PodcastFeedEntity.newFrom`); `null` = not known: sent by a device of an older version, or
     * while the episodes of a new subscription haven't arrived.
     */
    val newFrom: Long? = null,
    val previousUrls: List<String> = emptyList(),
    val movedAt: Long? = null,
    val addressOnly: Boolean = false,
)

/** [SyncKind.PROGRESS]. */
@Serializable
data class ProgressPayload(
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean = false,
    val finishedAt: Long? = null,
    val hidden: Boolean = false,
    val speed: Float? = null,
    val skipSilence: Boolean? = null,
    val volumeBoostDb: Int? = null,
)

/** [SyncKind.BOOK_EFFECTS]. */
@Serializable
data class EffectsPayload(
    val speed: Float? = null,
    val skipSilence: Boolean? = null,
    val volumeBoostDb: Int? = null,
)

/** [SyncKind.STAR]: the record itself is the star. */
@Serializable
data class StarPayload(val starredAt: Long)

/** [SyncKind.BOOKMARK]. */
@Serializable
data class BookmarkPayload(val title: String, val note: String = "", val createdAt: Long)

/**
 * [SyncKind.QUEUE]: the lists of `EpisodeQueue` with item keys ([SyncKeys.item]) instead of local book keys. [arrived]: the entries
 * of [order] that joined on their own (review7 O8); `null` from versions before 2026-12-05, which didn't note them.
 */
@Serializable
data class QueuePayload(
    val order: List<String> = emptyList(),
    val hidden: List<String> = emptyList(),
    val recentHidden: List<String> = emptyList(),
    val recentCleared: List<String> = emptyList(),
    val arrived: List<String>? = null,
) {
    /** Only the entries whose scope satisfies [keep]. */
    fun filter(keep: (scope: String) -> Boolean): QueuePayload {
        fun List<String>.kept() = filter { entry -> SyncKeys.splitItem(entry)?.first?.let(keep) == true }
        return QueuePayload(order.kept(), hidden.kept(), recentHidden.kept(), recentCleared.kept(), arrived?.kept())
    }

    /**
     * This state, with the entries of [previous] whose scope doesn't exist here ([known] is false) added behind: another device
     * may have them, they must not get lost because this device changed its lists.
     */
    fun keepingUnknown(previous: QueuePayload, known: (scope: String) -> Boolean): QueuePayload {
        val unknown = previous.filter { !known(it) }
        fun merge(mine: List<String>, theirs: List<String>) = (mine + theirs).distinct()
        return QueuePayload(
            merge(order, unknown.order),
            merge(hidden, unknown.hidden),
            merge(recentHidden, unknown.recentHidden),
            merge(recentCleared, unknown.recentCleared),
            if (arrived == null && unknown.arrived == null) null else merge(arrived.orEmpty(), unknown.arrived.orEmpty()),
        )
    }
}

/** [SyncKind.ARD_BOOK]. */
@Serializable
data class ArdBookPayload(val addedAt: Long)

/**
 * [SyncKind.LISTENING]: what one device listened to in one podcast, per episode and per day, in content time (ms). Unlike the other
 * kinds, titles are in here: they are copies taken while listening (`listening_stats`), and the podcast may not exist on the other
 * device. Entries sorted by key and day, so the same numbers always give the same text.
 */
@Serializable
data class ListeningPayload(
    val title: String,
    val items: List<ListeningItem> = emptyList(),
    val days: List<ListeningDay> = emptyList(),
)

/** An episode ([key] = its guid or audio address, as `listening_stats.itemKey`); [at] = last listened, 0 if unknown. */
@Serializable
data class ListeningItem(val key: String, val title: String, val ms: Long, val at: Long = 0)

/** A calendar day ([day] = `LocalDate.toEpochDay()`), [savedMs] saved by "Trim silence". */
@Serializable
data class ListeningDay(val day: Long, val ms: Long, val savedMs: Long = 0)

/**
 * [SyncKind.MUSIC_PLAYS]: the songs one device played in one month (UTC). [songs] once each, by the key of the backup; [plays] sorted
 * by start, each naming its song by its index in [songs]. The songs in the order of their first play, so the same plays always give
 * the same text ([MusicPlays.payload]).
 */
@Serializable
data class MusicPlaysPayload(
    val songs: List<PlayedSong> = emptyList(),
    val plays: List<MusicPlay> = emptyList(),
)

/** A song by its cross-device key (`UserSongKey`: normalized as when merging, [year] of its album, 0 if unknown). */
@Serializable
data class PlayedSong(val albumArtist: String, val album: String, val disc: Int, val track: Int, val title: String, val year: Int = 0)

/** A play: [song] is the index in [MusicPlaysPayload.songs], [at] the start (device clock), [ms] the time listened. */
@Serializable
data class MusicPlay(val song: Int, val at: Long, val ms: Long)
