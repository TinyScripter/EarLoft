package de.kleinabersmart.earloft.wear.download

import de.kleinabersmart.earloft.core.wearsync.WearDownloadError
import org.junit.Assert.assertEquals
import org.junit.Test

class NoPhoneCopyErrorTest {

    @Test
    fun `the reason names who could have had the file`() {
        assertEquals(WearDownloadError.PHONE_NO_COPY, noPhoneCopyError(phoneOnly = true, denied = false))
        assertEquals(WearDownloadError.SERVER_DENIED, noPhoneCopyError(phoneOnly = false, denied = true))
        assertEquals(WearDownloadError.SERVER_NO_PHONE_COPY, noPhoneCopyError(phoneOnly = false, denied = false))
    }
}
