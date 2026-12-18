package de.kleinabersmart.earloft.ui.permission

import de.kleinabersmart.earloft.core.data.share.HomeNetworkNames
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import de.kleinabersmart.earloft.core.ui.permission.blockedByHomeNetwork
import de.kleinabersmart.earloft.core.ui.permission.isHomeNetworkInput
import de.kleinabersmart.earloft.core.ui.permission.needsHomeNetworkAccess

/** When the app has to ask for the home network permission on its own (review4 T5). */
class HomeNetworkAccessTest {

    @Test
    fun `a server or feed on the home network needs the permission`() {
        assertEquals(true, needsHomeNetworkAccess(listOf("https://music.example.com", "http://192.168.0.140:8096")))
        assertEquals(true, needsHomeNetworkAccess(listOf("http://10.0.0.5/feed.xml")))
        assertEquals(true, needsHomeNetworkAccess(listOf("http://nas:4533")))
        assertEquals(true, needsHomeNetworkAccess(listOf("https://media.fritz.box/rss")))
    }

    @Test
    fun `public addresses and nothing at all need no permission`() {
        assertEquals(false, needsHomeNetworkAccess(emptyList()))
        assertEquals(false, needsHomeNetworkAccess(listOf("https://jellyfin.example.com", "https://feeds.example.org/show.xml")))
        assertEquals(false, needsHomeNetworkAccess(listOf("not an address")))
    }

    @Test
    fun `a home server under a public name counts once its name is looked up`() = runTest {
        // review6 9.9: "navidrome.example.net" pointing to 192.168.0.93 is blocked without the permission just the same.
        val address = "https://navidrome-at-home.example.net"
        assertEquals(false, needsHomeNetworkAccess(listOf(address)))

        HomeNetworkNames.learn(listOf(address), now = 0) { listOf("192.168.0.93") }

        assertEquals(true, needsHomeNetworkAccess(listOf(address)))
        // In a form without a scheme too, and the error hint follows.
        assertEquals(true, isHomeNetworkInput("navidrome-at-home.example.net"))
        assertEquals(true, blockedByHomeNetwork(unreachable = true, address = address, granted = false))
    }

    @Test
    fun `the device itself needs no permission, carrier-grade NAT does`() {
        // review4 Y22: Android counts 100.64/10 as local network, the loopback address not.
        assertEquals(false, needsHomeNetworkAccess(listOf("http://127.0.0.1:4533", "http://localhost:8096", "http://[::1]:13378")))
        assertEquals(true, needsHomeNetworkAccess(listOf("http://100.101.102.103:4533")))
    }
}
