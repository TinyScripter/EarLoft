package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.network.podcast.ardsounds.parseArdSoundsInput
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import de.kleinabersmart.earloft.core.network.podcast.splitCredentials
import de.kleinabersmart.earloft.core.model.ARD_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.LOCAL_BOOK_SERVER_ID
import de.kleinabersmart.earloft.core.model.isWebDavBook
import okhttp3.HttpUrl

/**
 * Keys that are the same on every device (`sync_konzept.md` 3). Locally, subscriptions and Audiobookshelf servers have
 * random IDs; in the sync they are named by their address instead.
 *
 * A book or episode lives in a *scope*: a subscription (`feed` + [feedKey]), the books from ARD Sounds (`ard`) or an
 * Audiobookshelf server (`abs` + its address). Parts are joined with [SEPARATOR], which occurs in none of them.
 */
object SyncKeys {
    const val SEPARATOR = "\u001F"
    const val QUEUE = "queue"

    private const val FEED = "feed:"
    private const val ARD = "ard"
    private const val ABS = "abs:"
    private const val DAV = "dav:"
    private const val DEVICE_BOOKS = "device"

    /**
     * The cross-device key of a subscription: the normalized address without credentials and without the scheme (`//host/path?query`),
     * for ARD Sounds `ardsounds:<show>`. `http` and `https` are the same feed: subscribing silently upgrades an address to HTTPS where
     * the host allows it, so one device may hold the other variant.
     */
    fun feedKey(url: String): String {
        parseArdSoundsInput(url)?.let { return it }
        val http = normalizeFeedUrl(url)?.splitCredentials()?.first ?: return url.trim()
        val port = if (http.port == HttpUrl.defaultPort(http.scheme)) "" else ":${http.port}"
        return "//" + http.host + port + http.encodedPath + (http.encodedQuery?.let { "?$it" } ?: "")
    }

    fun feedScope(feedKey: String) = FEED + feedKey

    val ardScope: String get() = ARD

    fun absScope(baseUrl: String) = ABS + baseUrl.trim().trimEnd('/')

    /**
     * A WebDAV share with audiobooks, by its folder's address (decision E11): progress and bookmarks of its books stay on the devices,
     * like those of the books on the device, and sync between them. Two devices reaching the share at different addresses don't match.
     */
    fun davScope(baseUrl: String) = DAV + baseUrl.trim().trimEnd('/')

    /** Whether [scope] is a WebDAV share's ([davScope]). */
    fun isDav(scope: String) = scope.startsWith(DAV)

    /** The subscription of a scope, `null` if it is not one. */
    fun feedKeyOf(scope: String): String? = scope.takeIf { it.startsWith(FEED) }?.removePrefix(FEED)

    fun isArd(scope: String) = scope == ARD

    /** The address of the Audiobookshelf server of a scope, `null` if it is not one. */
    fun absBaseUrlOf(scope: String): String? = scope.takeIf { it.startsWith(ABS) }?.removePrefix(ABS)

    /** A book or an episode. */
    fun item(scope: String, remoteId: String) = scope + SEPARATOR + remoteId

    /** A bookmark: book or episode and its position. */
    fun bookmark(scope: String, remoteId: String, positionMs: Long) = item(scope, remoteId) + SEPARATOR + positionMs

    /** The listening time of device [deviceId] (its sync ID) in the podcast [feedKey], or in the books of a [bookStatsScope]. */
    fun listening(deviceId: String, feedKey: String) = deviceId + SEPARATOR + feedKey

    /**
     * The source of books whose listening time syncs ([SyncKind.BOOK_LISTENING]) by the group of their statistics (the books'
     * `serverId`): the books on a device (all devices' together, though the files differ), ARD Sounds, or a WebDAV share by its
     * address ([names] knows the shares here; a group named by the address is one whose share isn't set up here). `null` for
     * Audiobookshelf, whose server counts the listening time of all devices itself.
     */
    fun bookStatsScope(groupKey: String, names: LocalSyncState): String? = when {
        groupKey == LOCAL_BOOK_SERVER_ID -> DEVICE_BOOKS
        groupKey == ARD_BOOK_SERVER_ID -> ARD
        isWebDavBook(groupKey) -> names.scopeOf(groupKey) ?: groupKey.takeIf { isDavAddress(it) }
        else -> null
    }

    /** The group of the statistics for the books of a [bookStatsScope] here; a share not set up here keeps its address. */
    fun bookStatsGroup(scope: String, names: LocalSyncState): String? = when {
        scope == DEVICE_BOOKS -> LOCAL_BOOK_SERVER_ID
        scope == ARD -> ARD_BOOK_SERVER_ID
        isDavAddress(scope) -> names.serverIdOf(scope) ?: scope
        else -> null
    }

    /** A [davScope], not the local ID of a share (`dav:` and a random ID, without a slash). */
    private fun isDavAddress(value: String) = value.startsWith(DAV) && '/' in value

    /**
     * The plays of music of device [deviceId] in [month] (`yyyy-MM`, UTC; [SyncKind.MUSIC_PLAYS]). Split like a [listening] key
     * ([splitListening]).
     */
    fun musicPlays(deviceId: String, month: String) = deviceId + SEPARATOR + month

    /** Device and feed key of a [listening] key; `null` if malformed. */
    fun splitListening(key: String): Pair<String, String>? =
        key.split(SEPARATOR, limit = 2).takeIf { it.size == 2 && it[0].isNotEmpty() && it[1].isNotEmpty() }?.let { it[0] to it[1] }

    /**
     * An address for a podcast known only by its [feedKey] (no subscription here): the key has no scheme, HTTPS is the likely one.
     */
    fun urlOf(feedKey: String): String = if (feedKey.startsWith("//")) "https:$feedKey" else feedKey

    /** Scope and remote ID of an [item] key; `null` if malformed. */
    fun splitItem(key: String): Pair<String, String>? =
        key.split(SEPARATOR, limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }

    /** Scope, remote ID and position of a [bookmark] key; `null` if malformed. */
    fun splitBookmark(key: String): Triple<String, String, Long>? {
        val parts = key.split(SEPARATOR)
        if (parts.size < 3) return null
        val position = parts.last().toLongOrNull() ?: return null
        return Triple(parts[0], parts.subList(1, parts.size - 1).joinToString(SEPARATOR), position)
    }
}
