package de.kleinabersmart.earloft.core.data.devicesync

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpodderConnectionTest {

    private fun secure(base: String, redirectedTo: String?) = GpodderConnection.secureBaseOf(base.toHttpUrl(), redirectedTo)?.toString()

    @Test
    fun `an http address redirected to https on the same host switches to https`() {
        assertEquals("https://cloud.example.org/", secure("http://cloud.example.org/", "https://cloud.example.org/index.php/apps/gpoddersync/subscriptions"))
        assertEquals("https://cloud.example.org/nc/", secure("http://cloud.example.org/nc/", "https://CLOUD.example.org/nc/index.php/x"))
    }

    @Test
    fun `the port of the redirect is taken over`() {
        assertEquals("https://nas.example.org:8443/", secure("http://nas.example.org:8080/", "https://nas.example.org:8443/api/2/x"))
    }

    @Test
    fun `other hosts, other schemes and missing targets stay errors`() {
        assertNull(secure("http://cloud.example.org/", "https://evil.example.com/"))
        assertNull(secure("http://cloud.example.org/", "http://cloud.example.org/other"))
        assertNull(secure("https://cloud.example.org/", "https://cloud.example.org/other"))
        assertNull(secure("http://cloud.example.org/", null))
        assertNull(secure("http://cloud.example.org/", "not a url"))
    }
}
