package de.kleinabersmart.earloft.core.data.share

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names that lead to the home network, for the checks of the phone's screens (review6 9.9). */
class HomeNetworkNamesTest {

    @After
    fun tearDown() = HomeNetworkNames.clear()

    @Test
    fun `a public name with a private address counts once looked up, one without an answer does not`() = runTest {
        val asked = mutableListOf<String>()
        val resolve: suspend (String) -> List<String> = { host ->
            asked += host
            when (host) {
                "music.example.net" -> listOf("192.168.0.93")
                "feeds.example.org" -> listOf("93.184.216.34")
                else -> emptyList()
            }
        }
        assertFalse(HomeNetworkNames.isHomeNetwork("https://music.example.net/"))

        HomeNetworkNames.learn(
            listOf("https://music.example.net/", "https://feeds.example.org/show.xml", "https://gone.example.com", "http://192.168.0.5:4533"),
            now = 0,
            resolve = resolve,
        )

        assertTrue(HomeNetworkNames.isHomeNetwork("https://MUSIC.example.net/rest/ping"))
        assertFalse(HomeNetworkNames.isHomeNetwork("https://feeds.example.org/show.xml"))
        assertFalse(HomeNetworkNames.isHomeNetwork("https://gone.example.com"))
        // An address of the home network needs no lookup.
        assertEquals(listOf("music.example.net", "feeds.example.org", "gone.example.com"), asked)
    }

    @Test
    fun `a name is looked up again only after a while, and a change shows`() = runTest {
        var address = "93.184.216.34"
        val url = "https://nas.example.net"
        HomeNetworkNames.learn(listOf(url), now = 0) { listOf(address) }
        val before = HomeNetworkNames.changes.value

        address = "10.0.0.7"
        HomeNetworkNames.learn(listOf(url), now = HomeNetworkNames.TTL_MS - 1) { listOf(address) }
        assertFalse(HomeNetworkNames.isHomeNetwork(url))

        HomeNetworkNames.learn(listOf(url), now = HomeNetworkNames.TTL_MS) { listOf(address) }
        assertTrue(HomeNetworkNames.isHomeNetwork(url))
        assertEquals(before + 1, HomeNetworkNames.changes.value)
    }
}
