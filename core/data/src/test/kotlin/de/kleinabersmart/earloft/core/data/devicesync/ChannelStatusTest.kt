package de.kleinabersmart.earloft.core.data.devicesync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ChannelStatus.unreachable]: the hint for a missing home network permission only fits an attempt that did not reach the server. */
class ChannelStatusTest {

    private fun failed(error: String) = ChannelStatus(lastSuccessAt = 1_000, lastError = error, lastErrorAt = 2_000)

    @Test
    fun `a timeout and a refused connection did not reach the server`() {
        assertTrue(failed("SocketTimeoutException: failed to connect to /192.168.0.10").unreachable)
        assertTrue(failed("ConnectException").unreachable)
        assertTrue(failed("UnknownHostException: Unable to resolve host").unreachable)
    }

    @Test
    fun `a server that answered badly was reached`() {
        assertFalse(failed("HttpStatusException: 500").unreachable)
        assertFalse(failed(SyncEngine.ERROR_AUTH).unreachable)
    }

    @Test
    fun `a success after the failure clears it`() {
        assertFalse(ChannelStatus(lastSuccessAt = 3_000, lastError = "SocketTimeoutException", lastErrorAt = 2_000).unreachable)
        assertFalse(ChannelStatus(lastSuccessAt = 3_000, lastError = null, lastErrorAt = 0).unreachable)
    }
}
