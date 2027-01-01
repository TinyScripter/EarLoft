package de.kleinabersmart.earloft.core.data.share

import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A home server under a public name with a public IPv6 address only (DynDNS behind DS-Lite). */
class OwnNetworkTest {

    private fun bytes(ip: String) = InetAddress.getByName(ip).address

    @Test
    fun `addresses count by their prefix`() {
        val own = bytes("2001:db8:12:3400:aaaa::1")

        assertTrue(OwnNetwork.samePrefix(bytes("2001:db8:12:3400::93"), own, 64))
        assertFalse(OwnNetwork.samePrefix(bytes("2001:db8:12:3401::93"), own, 64))
        assertTrue(OwnNetwork.samePrefix(bytes("2001:db8:12:34ff::93"), own, 56))
        assertFalse("without a network", OwnNetwork.samePrefix(bytes("2001:db8::1"), own, 0))
        assertFalse("IPv4", OwnNetwork.samePrefix(bytes("192.0.2.1"), own, 32))
    }

    @Test
    fun `a name with a public IPv6 address leads home only within the own network`() = runTest {
        val resolve: suspend (String) -> List<String> = { listOf("2001:db8:12:3400::93") }

        assertTrue(ShareLinks.leadsToHomeNetwork("https://nas.example.org", resolve, inOwnNetwork = { true }))
        assertFalse(ShareLinks.leadsToHomeNetwork("https://nas.example.org", resolve, inOwnNetwork = { false }))
    }

    @Test
    fun `a public IPv4 address is not asked about`() = runTest {
        assertFalse(ShareLinks.leadsToHomeNetwork("https://www.example.org", { listOf("93.184.216.34") }, inOwnNetwork = { true }))
    }
}
