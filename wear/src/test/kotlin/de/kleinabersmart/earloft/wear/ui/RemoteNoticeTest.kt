package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.core.wearsync.WearRemoteStateDto
import de.kleinabersmart.earloft.wear.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteNoticeTest {

    private val failed = WearRemoteStateDto(hasMedia = true, title = "Song", playFailed = true)

    @Test
    fun `a title the phone could not play is named as the reason it stands still`() {
        assertEquals(R.string.play_failed, remoteNotice(reachable = true, failed))
        assertNull(remoteNotice(reachable = true, failed.copy(playFailed = false)))
        assertNull(remoteNotice(reachable = true, failed.copy(isPlaying = true)))
        assertNull(remoteNotice(reachable = true, null))
    }

    @Test
    fun `without the phone that comes first`() {
        assertEquals(R.string.remote_unreachable, remoteNotice(reachable = false, failed))
    }
}
