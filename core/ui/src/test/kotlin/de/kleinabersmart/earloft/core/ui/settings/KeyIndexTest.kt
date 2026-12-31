package de.kleinabersmart.earloft.core.ui.settings

import androidx.compose.foundation.lazy.LazyListScope
import de.kleinabersmart.earloft.core.ui.components.group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Position of a row in a settings page, for opening the page there. */
class KeyIndexTest {

    private val page: LazyListScope.() -> Unit = {
        group("first") {
            row("a") {}
            row("b") {}
        }
        items(3, key = { "item-$it" }) {}
        item {}
        group("second", { "Title" }) { row("c") {} }
    }

    private fun indexOf(key: Any) = KeyIndex(key).apply(page).found

    @Test
    fun `rows count with headers and other entries`() {
        assertEquals(0, indexOf("a"))
        assertEquals(1, indexOf("b"))
        assertEquals(4, indexOf("item-2"))
        // After two rows, three items, one without a key and the header.
        assertEquals(6, indexOf("second"))
        assertEquals(7, indexOf("c"))
    }

    @Test
    fun `a row that isn't there has no position`() {
        assertNull(indexOf("missing"))
    }
}
