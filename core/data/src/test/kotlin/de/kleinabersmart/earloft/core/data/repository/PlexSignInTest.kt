package de.kleinabersmart.earloft.core.data.repository

import de.kleinabersmart.earloft.core.data.source.PlexSecret
import de.kleinabersmart.earloft.core.network.plex.PlexConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlexSignInTest {

    @Test
    fun `addresses are tried at home first, the plain local one before anything from outside, the relay last`() {
        val connections = listOf(
            PlexConnection("https", "139.162.175.123", 8443, "https://139-162-175-123.abc.plex.direct:8443", local = false, relay = true),
            PlexConnection("https", "84.1.2.3", 32400, "https://84-1-2-3.abc.plex.direct:32400", local = false, relay = false),
            PlexConnection("https", "192.168.0.144", 32400, "https://192-168-0-144.abc.plex.direct:32400", local = true, relay = false),
            PlexConnection("https", "fd00::1", 32400, "https://fd00-1.abc.plex.direct:32400", local = true, relay = false, ipv6 = true),
        )

        val hosts = PlexSignIn.candidates(connections).map { "${it.url.scheme}://${it.url.host}:${it.url.port}" + if (it.relay) " relay" else "" }

        assertEquals(
            listOf(
                "https://192-168-0-144.abc.plex.direct:32400",
                "https://fd00-1.abc.plex.direct:32400",
                "https://84-1-2-3.abc.plex.direct:32400",
                "http://192.168.0.144:32400",
                "https://139-162-175-123.abc.plex.direct:8443 relay",
            ),
            hosts,
        )
    }

    @Test
    fun `the secret keeps machine ID and token apart`() {
        val secret = PlexSecret("669df84d9e0be420", "jb_Xy:so")

        assertEquals(secret, PlexSecret.decode(secret.encode()))
        assertNull(PlexSecret.decode("onlyone"))
        assertNull(PlexSecret.decode(":token"))
        assertEquals("PlexSecret(669df84d9e0be420)", secret.toString())
    }
}
