package de.kleinabersmart.earloft.ui.components

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.FileUriExposedException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Links from feeds and servers never crash the app (review9 R9-2). Robolectric for `Intent` and `Uri`. */
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class SafeUriHandlerTest {

    @Test
    fun `a web link is opened as a view intent`() {
        val started = mutableListOf<Intent>()
        SafeUriHandler { started += it }.openUri("https://example.org/episode")
        assertEquals(Intent.ACTION_VIEW, started.single().action)
        assertEquals("https://example.org/episode", started.single().dataString)
    }

    @Test
    fun `a file link from copied show notes does not crash`() {
        // What Android throws for file:// in an intent with targetSdk >= 24 (StrictMode "death on file URI exposure").
        SafeUriHandler { throw FileUriExposedException("file:///C:/Users/test/notes.html exposed beyond app through Intent.getData()") }
            .openUri("file:///C:/Users/test/notes.html")
    }

    @Test
    fun `a link without a matching app or with a protected target does not crash`() {
        SafeUriHandler { throw ActivityNotFoundException() }.openUri("unknown-scheme:thing")
        SafeUriHandler { throw SecurityException("Permission Denial") }.openUri("content://other.app/secret")
    }
}
