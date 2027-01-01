package de.kleinabersmart.earloft.core.wearsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Phone and watch are updated separately: fields added after 1.2.0 must not break the other side (E15). */
class WearCompatibilityTest {

    @Test
    fun `the status of a watch with 1_2_0 has no error title and no retry`() {
        val status = WearCodec.decode<WearStatusDto>("""{"usedBytes":5,"lastErrorCode":"PHONE_UNREACHABLE","updatedAt":7}""".encodeToByteArray())
        assertEquals("PHONE_UNREACHABLE", status.lastErrorCode)
        assertNull(status.lastErrorTitle)
        assertNull(status.lastErrorAt)
        assertFalse(status.retrySupported)
    }

    @Test
    fun `an episode from a phone with 1_2_0 has no date and duration`() {
        val json = """{"id":1,"title":"Episode","author":"Podcast","serverId":"s","remoteId":"r"}"""
        val episode = WearCodec.decode<WearRemoteBookDto>(json.encodeToByteArray())
        assertNull(episode.publishedAt)
        assertNull(episode.durationMs)
    }

    @Test
    fun `fields the other side doesn't know are skipped`() {
        val status = WearCodec.decode<WearStatusDto>("""{"usedBytes":5,"addedLater":{"a":[1]}}""".encodeToByteArray())
        assertEquals(5, status.usedBytes)
    }
}
