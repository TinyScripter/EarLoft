package de.kleinabersmart.earloft.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastMediaCacheTest {

    @Test
    fun `a Google Home and groups break off Ogg files, other receivers don't`() {
        assertTrue(breaksOffOgg("Google Home"))
        assertTrue(breaksOffOgg("Google Cast Group"))
        assertFalse(breaksOffOgg("Google Home Mini"))
        assertFalse(breaksOffOgg("Google Nest Hub"))
        assertFalse(breaksOffOgg("Chromecast"))
        assertFalse(breaksOffOgg(null))
    }
}
