package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.wear.sync.SelectionChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnWatchStateTest {

    @Test
    fun `download, then progress, then remove`() {
        assertEquals(OnWatchStatus.NOT_ON_WATCH, onWatchState(confirmed = false, wanted = null, progress = null, refused = null).status)

        // Tapped, the manifest is still on its way: downloading, without percent.
        val requested = onWatchState(confirmed = false, wanted = true, progress = null, refused = null)
        assertEquals(OnWatchStatus.DOWNLOADING, requested.status)
        assertNull(requested.progress)

        val loading = onWatchState(confirmed = true, wanted = null, progress = 0.23f, refused = null)
        assertEquals(OnWatchStatus.DOWNLOADING, loading.status)
        assertEquals(0.23f, loading.progress)

        assertEquals(OnWatchStatus.ON_WATCH, onWatchState(confirmed = true, wanted = null, progress = 1f, refused = null).status)
        assertEquals(OnWatchStatus.REMOVING, onWatchState(confirmed = true, wanted = false, progress = 1f, refused = null).status)
    }

    @Test
    fun `a refused tap keeps its reason, a sent one shows none`() {
        // Held: not "Phone not reachable", which it was before although the phone was connected (review6 XN15).
        assertEquals(SelectionChange.HELD, onWatchState(confirmed = true, wanted = null, progress = 1f, refused = SelectionChange.HELD).refused)
        assertEquals(SelectionChange.NO_PHONE, onWatchState(confirmed = true, wanted = null, progress = 1f, refused = SelectionChange.NO_PHONE).refused)
        assertNull(onWatchState(confirmed = true, wanted = null, progress = 1f, refused = SelectionChange.SENT).refused)
    }

    @Test
    fun `a failed download is only reported while it keeps the button below 100 percent`() {
        assertEquals(true, onWatchState(confirmed = true, wanted = null, progress = 0f, refused = null, downloadFailed = true).downloadFailed)
        assertEquals(false, onWatchState(confirmed = true, wanted = false, progress = 0f, refused = null, downloadFailed = true).downloadFailed)
    }
}
