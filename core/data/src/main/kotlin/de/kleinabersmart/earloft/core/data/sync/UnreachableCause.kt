package de.kleinabersmart.earloft.core.data.sync

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Why a server couldn't be reached, as far as the user can do something about it. The exception's own text is technical and
 * English; it stays next to this as the reason, for "Details".
 */
enum class UnreachableCause {
    /** No such name: a typo in the address, or no network to look it up in. */
    UNKNOWN_ADDRESS,

    /** Nothing answers there: the server is off, the port is wrong, or the device is in another network. */
    NO_ANSWER,

    /** The encrypted connection failed: the certificate, or a port that only speaks HTTP. */
    NOT_SECURE,

    /** Anything else, e.g. an HTTP error of a proxy in front of the server. */
    OTHER,
    ;

    companion object {
        /** Looks through the causes as well: the network exception may be wrapped. */
        fun of(e: Throwable): UnreachableCause =
            generateSequence(e) { it.cause }.take(MAX_DEPTH).firstNotNullOfOrNull { cause ->
                when (cause) {
                    is UnknownHostException -> UNKNOWN_ADDRESS
                    is SocketTimeoutException, is ConnectException, is NoRouteToHostException -> NO_ANSWER
                    is SSLException -> NOT_SECURE
                    else -> null
                }
            } ?: OTHER

        private const val MAX_DEPTH = 8
    }
}
