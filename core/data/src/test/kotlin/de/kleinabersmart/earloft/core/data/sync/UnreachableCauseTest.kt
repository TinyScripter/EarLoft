package de.kleinabersmart.earloft.core.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class UnreachableCauseTest {

    @Test
    fun `network errors map to what the user can check`() {
        assertEquals(UnreachableCause.UNKNOWN_ADDRESS, UnreachableCause.of(UnknownHostException("musik.example.com")))
        assertEquals(UnreachableCause.NO_ANSWER, UnreachableCause.of(ConnectException("refused")))
        assertEquals(UnreachableCause.NO_ANSWER, UnreachableCause.of(SocketTimeoutException()))
        assertEquals(UnreachableCause.NO_ANSWER, UnreachableCause.of(NoRouteToHostException()))
        assertEquals(UnreachableCause.NOT_SECURE, UnreachableCause.of(SSLHandshakeException("certificate")))
        assertEquals(UnreachableCause.OTHER, UnreachableCause.of(IOException("HTTP 502")))
    }

    @Test
    fun `a wrapped network error counts as well`() {
        assertEquals(UnreachableCause.UNKNOWN_ADDRESS, UnreachableCause.of(IOException("sync failed", UnknownHostException())))
    }
}
