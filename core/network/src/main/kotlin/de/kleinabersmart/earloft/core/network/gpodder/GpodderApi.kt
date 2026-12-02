package de.kleinabersmart.earloft.core.network.gpodder

import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.await
import de.kleinabersmart.earloft.core.network.notStored
import de.kleinabersmart.earloft.core.network.podcast.PODCAST_USER_AGENT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/** Which API the server speaks (`sync_konzept.md` 5.1). */
enum class GpodderDialect {
    /** gpodder API v2: gpodder.net, self-hosted mygpo, oPodSync. Subscriptions per device. */
    GPODDER,

    /** Nextcloud app "GPodder Sync" (also oPodSync): no devices, subscriptions per account. */
    NEXTCLOUD,
}

/**
 * A sync server and the account on it. For Nextcloud, [password] is an app password. [onServerTime] gets the time of every answer
 * (`Date` header, ms) together with the device time it arrived at, to estimate the clock offset.
 */
class GpodderServer(
    val dialect: GpodderDialect,
    val baseUrl: HttpUrl,
    val username: String,
    val password: String,
    val onServerTime: (serverMs: Long, deviceMs: Long) -> Unit = { _, _ -> },
) {
    override fun toString() = "GpodderServer($dialect, $baseUrl, $username)"
}

/** The answer didn't come from a sync server (wrong address, login page, error page of a proxy). */
class NotGpodderException(message: String, cause: Throwable? = null) : UnexpectedResponseException(message, cause)

/**
 * The calls of the gpodder API v2 and of the Nextcloud app "GPodder Sync" (`sync_konzept.md` 5). Credentials go as HTTP Basic
 * with every request; errors as [HttpStatusException] (401: wrong credentials). Answers are not cached.
 */
@Singleton
class GpodderApi @Inject constructor(client: OkHttpClient) {

    /**
     * No redirects between HTTP and HTTPS in either direction (OkHttp has one switch for both): HTTPS → HTTP would send the password
     * in the clear. HTTP → HTTPS is left to the caller, which finds the target in [HttpStatusException.redirectedTo] when connecting
     * (review6 X36). OkHttp drops the password on a redirect to another host.
     */
    private val client: OkHttpClient = client.newBuilder().followSslRedirects(false).build()

    /** Checks address and credentials. */
    suspend fun checkLogin(server: GpodderServer) {
        when (server.dialect) {
            GpodderDialect.GPODDER -> execute(server, request(server, v2(server, "auth", server.username, "login.json")).post(EMPTY))
            GpodderDialect.NEXTCLOUD -> subscriptionChanges(server, deviceId = "", since = System.currentTimeMillis() / 1000)
        }
    }

    /** The devices of the account (gpodder API v2; Nextcloud has none: empty). */
    suspend fun devices(server: GpodderServer): List<GpDevice> = when (server.dialect) {
        GpodderDialect.GPODDER -> decode(ListSerializer(GpDevice.serializer()), get(server, v2(server, "devices", "${server.username}.json")))
        GpodderDialect.NEXTCLOUD -> emptyList()
    }

    /**
     * All subscriptions of the account with title (gpodder.net, API v1 `subscriptions/{user}.json`); servers without it may answer
     * with addresses only or not at all. Nothing for Nextcloud.
     */
    suspend fun allSubscriptions(server: GpodderServer): List<GpPodcast> = when (server.dialect) {
        GpodderDialect.GPODDER -> {
            val url = server.baseUrl.newBuilder().addPathSegment("subscriptions").addPathSegment("${server.username}.json").build()
            decode(ListSerializer(GpPodcast.serializer()), get(server, url))
        }
        GpodderDialect.NEXTCLOUD -> emptyList()
    }

    /** Creates or renames this device (gpodder API v2; nothing for Nextcloud). */
    suspend fun updateDevice(server: GpodderServer, deviceId: String, caption: String) {
        if (server.dialect != GpodderDialect.GPODDER) return
        val body = JSON.encodeToString(DeviceUpdate.serializer(), DeviceUpdate(caption, "mobile"))
        execute(server, request(server, v2(server, "devices", server.username, "$deviceId.json")).post(body.toRequestBody(JSON_TYPE)))
    }

    /** Subscriptions of [deviceId] added and removed since [since] (0: all). For Nextcloud those of the account. */
    suspend fun subscriptionChanges(server: GpodderServer, deviceId: String, since: Long): GpSubscriptionChanges {
        val url = when (server.dialect) {
            GpodderDialect.GPODDER -> v2(server, "subscriptions", server.username, "$deviceId.json")
            GpodderDialect.NEXTCLOUD -> nextcloud(server, "subscriptions")
        }.newBuilder().addQueryParameter("since", since.toString()).build()
        return decode(GpSubscriptionChanges.serializer(), get(server, url))
    }

    /** Sends added and removed subscriptions of [deviceId]. */
    suspend fun uploadSubscriptionChanges(server: GpodderServer, deviceId: String, add: List<String>, remove: List<String>): GpUploadResult {
        val url = when (server.dialect) {
            GpodderDialect.GPODDER -> v2(server, "subscriptions", server.username, "$deviceId.json")
            GpodderDialect.NEXTCLOUD -> nextcloud(server, "subscription_change", "create")
        }
        val body = JSON.encodeToString(GpSubscriptionUpload.serializer(), GpSubscriptionUpload(add, remove))
        return decode(GpUploadResult.serializer(), execute(server, request(server, url).post(body.toRequestBody(JSON_TYPE))))
    }

    /**
     * Episode actions of all devices since [since] (seconds, by the time the actions carry). [aggregated]: only the newest per
     * episode (gpodder API v2; Nextcloud keeps only that anyway). gpodder.net answers with at most 1000 actions; the caller pages with
     * the returned timestamp. Actions come with their names in lower case.
     */
    suspend fun episodeActions(server: GpodderServer, since: Long, aggregated: Boolean = false): GpEpisodeActions {
        val url = when (server.dialect) {
            GpodderDialect.GPODDER -> v2(server, "episodes", "${server.username}.json").newBuilder()
                .addQueryParameter("since", since.toString())
                .apply { if (aggregated) addQueryParameter("aggregated", "true") }
                .build()
            // Later versions only answer "play" without allActions.
            GpodderDialect.NEXTCLOUD -> nextcloud(server, "episode_action").newBuilder()
                .addQueryParameter("since", since.toString())
                .addQueryParameter("allActions", "true")
                .build()
        }
        val answer = decode(GpEpisodeActions.serializer(), get(server, url))
        return answer.copy(actions = answer.actions.map { it.copy(action = it.action.lowercase()) })
    }

    /** Sends episode actions. */
    suspend fun uploadEpisodeActions(server: GpodderServer, actions: List<GpEpisodeAction>): GpUploadResult {
        val url = when (server.dialect) {
            GpodderDialect.GPODDER -> v2(server, "episodes", "${server.username}.json")
            GpodderDialect.NEXTCLOUD -> nextcloud(server, "episode_action", "create")
        }
        val body = UPLOAD_JSON.encodeToString(ListSerializer(GpEpisodeAction.serializer()), actions)
        return decode(GpUploadResult.serializer(), execute(server, request(server, url).post(body.toRequestBody(JSON_TYPE))))
    }

    private fun v2(server: GpodderServer, vararg segments: String): HttpUrl =
        server.baseUrl.newBuilder().addPathSegments("api/2").apply { segments.forEach(::addPathSegment) }.build()

    private fun nextcloud(server: GpodderServer, vararg segments: String): HttpUrl =
        server.baseUrl.newBuilder().addPathSegments("index.php/apps/gpoddersync").apply { segments.forEach(::addPathSegment) }.build()

    private fun request(server: GpodderServer, url: HttpUrl): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", Credentials.basic(server.username, server.password, Charsets.UTF_8))
        .header("User-Agent", PODCAST_USER_AGENT)
        .header("Accept", "application/json")

    private suspend fun get(server: GpodderServer, url: HttpUrl): String = execute(server, request(server, url).get())

    private suspend fun execute(server: GpodderServer, builder: Request.Builder): String = withContext(Dispatchers.IO) {
        client.newCall(builder.build().notStored()).await().use { response ->
            reportTime(server, response)
            if (!response.isSuccessful) {
                val target = if (response.isRedirect) response.header("Location")?.let { response.request.url.resolve(it) } else null
                throw HttpStatusException(response.code, redirectedTo = target?.toString())
            }
            response.body.string()
        }
    }

    private fun reportTime(server: GpodderServer, response: Response) {
        val date: Date = response.headers.getDate("Date") ?: return
        server.onServerTime(date.time, response.receivedResponseAtMillis)
    }

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
        JSON.decodeFromString(serializer, text.ifBlank { "{}" })
    } catch (e: SerializationException) {
        throw NotGpodderException("No sync server response", e)
    } catch (e: IllegalArgumentException) {
        throw NotGpodderException("No sync server response", e)
    }

    @kotlinx.serialization.Serializable
    private data class DeviceUpdate(val caption: String, val type: String)

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** Fields without a value stay out: the servers reject `null` where they expect a number. */
        val UPLOAD_JSON = Json { explicitNulls = false; encodeDefaults = false }
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        val EMPTY = ByteArray(0).toRequestBody(null)
    }
}
