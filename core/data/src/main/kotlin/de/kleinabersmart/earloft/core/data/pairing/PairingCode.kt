package de.kleinabersmart.earloft.core.data.pairing

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64

/**
 * What the car shows as QR code to be paired with the phone (concept 18.4a): the pairing's random [id], the car's one-time
 * [publicKey] (EC P-256, X.509), the start of a hash of the car's Google Drive account ([accountHash], `null` if unknown) and the
 * car's [deviceName]. Written as `earloft://pair?v=1&id=…&k=…&a=…&n=…`.
 */
class PairingCode(
    val id: ByteArray,
    val publicKey: ByteArray,
    val accountHash: String?,
    val deviceName: String,
) {
    /** [id] as it appears in the code and in the name of the file in Drive. */
    val idText: String get() = BASE64.encodeToString(id)

    fun toUri(): String = buildString {
        append(PREFIX).append("v=").append(VERSION)
        append("&id=").append(idText)
        append("&k=").append(BASE64.encodeToString(publicKey))
        accountHash?.let { append("&a=").append(it) }
        append("&n=").append(URLEncoder.encode(deviceName.take(MAX_NAME), Charsets.UTF_8.name()))
    }

    /** Whether the car uses the Google account [email] for Drive; `true` if the car didn't tell its account. */
    fun matchesAccount(email: String?): Boolean = accountHash == null || (email != null && accountHash == accountHash(email))

    companion object {
        private const val PREFIX = "earloft://pair?"
        private const val VERSION = 1
        private const val MAX_NAME = 60
        const val ID_BYTES = 16
        private val BASE64 = Base64.getUrlEncoder().withoutPadding()
        private val BASE64_DECODER = Base64.getUrlDecoder()

        /** The first 8 hex digits of SHA-256 of the lower-case address: enough to notice another account, without showing it. */
        fun accountHash(email: String): String =
            MessageDigest.getInstance("SHA-256").digest(email.trim().lowercase().toByteArray()).joinToString("") { "%02x".format(it) }.take(8)

        /** The code read from a QR code; `null` if it is none of EarLoft's or comes from a newer version. */
        fun parse(text: String): PairingCode? {
            if (!text.startsWith(PREFIX)) return null
            val params = try {
                text.removePrefix(PREFIX).split('&').mapNotNull { part ->
                    val at = part.indexOf('=')
                    if (at <= 0) null else part.substring(0, at) to URLDecoder.decode(part.substring(at + 1), Charsets.UTF_8.name())
                }.toMap()
            } catch (_: IllegalArgumentException) {
                // Broken escape (`%zz`).
                return null
            }
            if (params["v"] != VERSION.toString()) return null
            val id = params["id"]?.let(::decode)?.takeIf { it.size == ID_BYTES } ?: return null
            val key = params["k"]?.let(::decode)?.takeIf { it.isNotEmpty() } ?: return null
            val hash = params["a"]?.let { a ->
                // A damaged hash must not count as "no account given", which would match every account.
                a.takeIf { it.length == 8 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } } ?: return null
            }
            return PairingCode(id, key, hash, params["n"].orEmpty().take(MAX_NAME))
        }

        private fun decode(text: String): ByteArray? = try {
            BASE64_DECODER.decode(text)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
