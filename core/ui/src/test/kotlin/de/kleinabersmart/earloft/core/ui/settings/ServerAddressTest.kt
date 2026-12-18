package de.kleinabersmart.earloft.core.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerAddressTest {

    @Test
    fun `a share's folder is shown with its escapes decoded`() {
        assertEquals("http://nas:3923/earloft/Hörbücher/", readableAddress("http://nas:3923/earloft/H%C3%B6rb%C3%BCcher/"))
        assertEquals("https://dav.example/Meine Musik", readableAddress("https://dav.example/Meine%20Musik"))
    }

    @Test
    fun `an address without escapes or not a web address stays as it is`() {
        assertEquals("https://navidrome.example", readableAddress("https://navidrome.example"))
        assertEquals("nas%20share", readableAddress("nas%20share"))
    }

    @Test
    fun `only the path is decoded`() {
        assertEquals("http://nas/a b/?q=%20", readableAddress("http://nas/a%20b/?q=%20"))
    }
}
