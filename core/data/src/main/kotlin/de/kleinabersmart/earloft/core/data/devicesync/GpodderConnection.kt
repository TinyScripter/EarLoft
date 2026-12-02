package de.kleinabersmart.earloft.core.data.devicesync

import android.util.Log
import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.gpodder.GpodderApi
import de.kleinabersmart.earloft.core.network.gpodder.GpodderDialect
import de.kleinabersmart.earloft.core.network.gpodder.GpodderServer
import de.kleinabersmart.earloft.core.network.podcast.normalizeFeedUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Subscriptions of another device of the gpodder account that are not here; [titles] by address, as far as the server knows them. */
data class OtherDeviceFeeds(
    val deviceId: String,
    val caption: String,
    val urls: List<String>,
    val titles: Map<String, String> = emptyMap(),
)

/** Connecting and disconnecting a gpodder or Nextcloud account (`sync_konzept.md` 5.2, 6). */
@Singleton
class GpodderConnection @Inject constructor(
    private val api: GpodderApi,
    private val settings: DeviceSyncSettings,
    private val identity: DeviceIdentity,
    private val engine: SyncEngine,
    private val channel: GpodderChannel,
    private val applier: SyncApplier,
    private val ledger: SyncLedger,
    private val reader: SyncStateReader,
    private val clock: ClockOffset,
) {
    /** This installation on the server: `earloft-` and 8 characters of its ID (allowed: letters, digits, `.`, `-`, `_`). */
    val deviceId: String get() = DEVICE_PREFIX + identity.deviceId.take(8)

    val deviceCaption: String get() = "EarLoft (${identity.deviceName})"

    /**
     * Checks address and credentials, registers this device (gpodder API v2) and stores the account. The next exchange is a first
     * one. [address] without scheme means HTTPS; an `http://` address that the server redirects to HTTPS on the same host is changed
     * to HTTPS and checked again (review6 X36). @throws java.io.IOException (`HttpStatusException` 401: wrong credentials).
     *
     * [keepState]: signing in again with a new password after the server rejected the old one (review6 X33): the account stays the
     * same, so what was exchanged stays known and the next exchange is not a first one.
     */
    suspend fun connect(dialect: GpodderDialect, address: String, username: String, password: String, keepState: Boolean = false) {
        var baseUrl = baseUrlOf(address) ?: throw IllegalArgumentException("Invalid address")
        fun serverAt(url: HttpUrl) = GpodderServer(dialect, url, username.trim(), password, onServerTime = clock::sample)
        var server = serverAt(baseUrl)
        try {
            api.checkLogin(server)
        } catch (e: HttpStatusException) {
            baseUrl = secureBaseOf(baseUrl, e.redirectedTo) ?: throw e
            server = serverAt(baseUrl)
            api.checkLogin(server)
        }
        api.updateDevice(server, deviceId, deviceCaption)
        if (!keepState) engine.forget(channel)
        settings.setGpodder(GpodderAccount(dialect, baseUrl.toString(), username.trim(), deviceId), password)
    }

    /**
     * The account goes first, under the lock of the sync: a run waiting for it finds the channel off ([SyncEngine.run]). The other way
     * round, a run starting between forgetting and clearing saw a connected channel without a cursor and sent a whole first exchange
     * to the account being disconnected (review6 9.3, X19).
     */
    suspend fun disconnect() {
        ledger.lock.withLock { settings.clearGpodder() }
        engine.forget(channel)
    }

    /**
     * The subscriptions of the account's other devices that this device doesn't have (gpodder API v2; Nextcloud has subscriptions per
     * account, they come with the first exchange anyway).
     */
    suspend fun otherDevicesFeeds(): List<OtherDeviceFeeds> {
        val (server, account) = channel.server()
        if (server.dialect != GpodderDialect.GPODDER) return emptyList()
        val here = reader.names().feedIds.keys
        val others = api.devices(server).filter { it.id != account.deviceId && it.subscriptions > 0 }.mapNotNull { device ->
            val urls = api.subscriptionChanges(server, device.id, since = 0).add.filter { SyncKeys.feedKey(it) !in here }
            urls.takeIf { it.isNotEmpty() }?.let { OtherDeviceFeeds(device.id, device.caption.ifBlank { device.id }, it.distinct()) }
        }
        if (others.isEmpty()) return others
        val titles = titlesOf(server)
        return others.map { device ->
            device.copy(titles = device.urls.mapNotNull { url -> titles[SyncKeys.feedKey(url)]?.let { url to it } }.toMap())
        }
    }

    /** Titles of the account's subscriptions by key; empty if the server doesn't tell them (only an address is shown then). */
    private suspend fun titlesOf(server: GpodderServer): Map<String, String> = try {
        api.allSubscriptions(server).filter { it.title.isNotBlank() }.associate { SyncKeys.feedKey(it.url) to it.title.trim() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.i(TAG, "No titles from the server (${e.javaClass.simpleName})")
        emptyMap()
    }

    /** Subscribes to [urls] (taken over from other devices); they go to the server with the next exchange. */
    suspend fun adopt(urls: Collection<String>): AdoptResult = ledger.lock.withLock {
        ledger.refreshLocked()
        val now = clock.now()
        val records = urls.distinct().map { url ->
            SyncRecord(SyncKind.FEED, SyncKeys.feedKey(url), now, false, ADOPTED_ORIGIN, FeedPayload.serializer().encode(FeedPayload(url, addressOnly = true)))
        }
        applier.adopt(records, applyDeletions = false)
    }

    companion object {
        private const val TAG = "GpodderConnection"
        const val DEVICE_PREFIX = "earloft-"

        /** Origin of subscriptions taken over by hand: unlike [GpodderChannel.ID], they are sent to the server. */
        const val ADOPTED_ORIGIN = "adopted"

        const val GPODDER_NET = "https://gpodder.net/"

        /**
         * [base] over HTTPS if it is `http://` and the server answered with a redirect ([redirectedTo]) to HTTPS on the same host
         * (the port may differ); otherwise `null`. Only HTTP → HTTPS: the answer is untrusted, a redirect to another host stays an error.
         */
        fun secureBaseOf(base: HttpUrl, redirectedTo: String?): HttpUrl? {
            val target = redirectedTo?.toHttpUrlOrNull() ?: return null
            if (base.isHttps || !target.isHttps || !target.host.equals(base.host, ignoreCase = true)) return null
            return base.newBuilder().scheme("https").port(target.port).build()
        }

        /** The base address with a trailing slash; without scheme HTTPS. */
        fun baseUrlOf(address: String): HttpUrl? {
            val url = normalizeFeedUrl(address) ?: return null
            return url.newBuilder().query(null).fragment(null).build().let { u ->
                if (u.encodedPath.endsWith("/")) u else u.newBuilder().addPathSegment("").build()
            }
        }
    }
}
