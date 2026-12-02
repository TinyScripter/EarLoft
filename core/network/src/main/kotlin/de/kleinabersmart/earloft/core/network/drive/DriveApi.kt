package de.kleinabersmart.earloft.core.network.drive

import de.kleinabersmart.earloft.core.network.HttpStatusException
import de.kleinabersmart.earloft.core.network.UnexpectedResponseException
import de.kleinabersmart.earloft.core.network.await
import de.kleinabersmart.earloft.core.network.notStored
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** A file in the app's hidden folder in Google Drive. */
@Serializable
data class DriveFile(
    val id: String,
    val name: String = "",
    val modifiedTime: String? = null,
    val md5Checksum: String? = null,
    val size: String? = null,
    val appProperties: Map<String, String> = emptyMap(),
) {
    /** [modifiedTime] in ms; 0 if unknown. */
    val modifiedAtMs: Long
        get() = modifiedTime?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0
}

@Serializable
private data class DriveFileList(
    val files: List<DriveFile> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
private data class DriveFileMetadata(
    val name: String,
    val parents: List<String>,
    val appProperties: Map<String, String>,
    @SerialName("mimeType") val mimeType: String,
)

@Serializable
private data class DriveAbout(val user: DriveUser? = null)

@Serializable
private data class DriveUser(val emailAddress: String? = null)

/** Metadata of an update: only the app properties (`parents` can't be written there). */
@Serializable
private data class DriveProperties(val appProperties: Map<String, String>)

/**
 * Google Drive REST v3 on the hidden app folder (`appDataFolder`, scope `drive.appdata`; `sync_konzept.md` 4), with OkHttp only.
 * [token] is an OAuth access token; a 401 ([HttpStatusException]) means it expired or the access was revoked. [onServerTime] gets
 * the time of every answer together with the device time, to estimate the clock offset.
 */
@Singleton
class DriveApi(client: OkHttpClient, private val baseUrl: HttpUrl) {

    @Inject
    constructor(client: OkHttpClient) : this(client, "https://www.googleapis.com/".toHttpUrl())

    private val client: OkHttpClient = client.newBuilder().followSslRedirects(false).build()

    /** All files of the app folder. */
    suspend fun list(token: String, onServerTime: (Long, Long) -> Unit = { _, _ -> }): List<DriveFile> {
        val files = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val url = baseUrl.newBuilder().addPathSegments("drive/v3/files")
                .addQueryParameter("spaces", APP_FOLDER)
                .addQueryParameter("fields", "nextPageToken,files($FIELDS)")
                .addQueryParameter("pageSize", "100")
                .apply { page?.let { addQueryParameter("pageToken", it) } }
                .build()
            val answer = decode(DriveFileList.serializer(), String(execute(token, Request.Builder().url(url).get(), onServerTime)))
            files += answer.files
            page = answer.nextPageToken
        } while (page != null)
        return files
    }

    /** The e-mail address of the Google account the token belongs to; `null` if Drive doesn't tell it. */
    suspend fun accountEmail(token: String, onServerTime: (Long, Long) -> Unit = { _, _ -> }): String? {
        val url = baseUrl.newBuilder().addPathSegments("drive/v3/about").addQueryParameter("fields", "user(emailAddress)").build()
        val about = decode(DriveAbout.serializer(), String(execute(token, Request.Builder().url(url).get(), onServerTime)))
        return about.user?.emailAddress?.takeIf { it.isNotBlank() }
    }

    /** The contents of a file. */
    suspend fun download(token: String, fileId: String, onServerTime: (Long, Long) -> Unit = { _, _ -> }): ByteArray {
        val url = baseUrl.newBuilder().addPathSegments("drive/v3/files").addPathSegment(fileId).addQueryParameter("alt", "media").build()
        return execute(token, Request.Builder().url(url).get(), onServerTime)
    }

    /** Creates a file in the app folder (multipart: metadata, then contents; files of a few MB at most). */
    suspend fun create(
        token: String,
        name: String,
        appProperties: Map<String, String>,
        contents: ByteArray,
        onServerTime: (Long, Long) -> Unit = { _, _ -> },
    ): DriveFile {
        val metadata = JSON.encodeToString(DriveFileMetadata.serializer(), DriveFileMetadata(name, listOf(APP_FOLDER), appProperties, CONTENT_TYPE))
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toRequestBody(JSON_TYPE))
            .addPart(contents.toRequestBody(CONTENT_TYPE.toMediaType()))
            .build()
        val url = baseUrl.newBuilder().addPathSegments("upload/drive/v3/files")
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FIELDS)
            .build()
        return decode(DriveFile.serializer(), String(execute(token, Request.Builder().url(url).post(body), onServerTime)))
    }

    /** Replaces the contents of a file. */
    suspend fun update(token: String, fileId: String, contents: ByteArray, onServerTime: (Long, Long) -> Unit = { _, _ -> }): DriveFile {
        val url = baseUrl.newBuilder().addPathSegments("upload/drive/v3/files").addPathSegment(fileId)
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", FIELDS)
            .build()
        val request = Request.Builder().url(url).patch(contents.toRequestBody(CONTENT_TYPE.toMediaType()))
        return decode(DriveFile.serializer(), String(execute(token, request, onServerTime)))
    }

    /** Sets [appProperties] of a file (others stay). */
    suspend fun updateProperties(
        token: String,
        fileId: String,
        appProperties: Map<String, String>,
        onServerTime: (Long, Long) -> Unit = { _, _ -> },
    ): DriveFile {
        val url = baseUrl.newBuilder().addPathSegments("drive/v3/files").addPathSegment(fileId)
            .addQueryParameter("fields", FIELDS)
            .build()
        val metadata = JSON.encodeToString(DriveProperties.serializer(), DriveProperties(appProperties))
        val request = Request.Builder().url(url).patch(metadata.toRequestBody(JSON_TYPE))
        return decode(DriveFile.serializer(), String(execute(token, request, onServerTime)))
    }

    /** Deletes a file; one that is gone already counts as deleted. */
    suspend fun delete(token: String, fileId: String, onServerTime: (Long, Long) -> Unit = { _, _ -> }) {
        val url = baseUrl.newBuilder().addPathSegments("drive/v3/files").addPathSegment(fileId).build()
        try {
            execute(token, Request.Builder().url(url).delete(), onServerTime)
        } catch (e: HttpStatusException) {
            if (e.status != 404) throw e
        }
    }

    private suspend fun execute(token: String, builder: Request.Builder, onServerTime: (Long, Long) -> Unit): ByteArray =
        withContext(Dispatchers.IO) {
            val request = builder.header("Authorization", "Bearer $token").build().notStored()
            client.newCall(request).await().use { response ->
                reportTime(response, onServerTime)
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                response.body.bytes()
            }
        }

    private fun reportTime(response: Response, onServerTime: (Long, Long) -> Unit) {
        val date = response.headers.getDate("Date") ?: return
        onServerTime(date.time, response.receivedResponseAtMillis)
    }

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, text: String): T = try {
        JSON.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw UnexpectedResponseException("No Drive response", e)
    } catch (e: IllegalArgumentException) {
        throw UnexpectedResponseException("No Drive response", e)
    } catch (e: DateTimeParseException) {
        throw UnexpectedResponseException("No Drive response", e)
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val APP_FOLDER = "appDataFolder"
        private const val FIELDS = "id,name,modifiedTime,md5Checksum,size,appProperties"
        private const val CONTENT_TYPE = "application/gzip"
        private val JSON = Json { ignoreUnknownKeys = true }
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
