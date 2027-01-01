package de.kleinabersmart.earloft.core.ui.settings

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * "Show this row" for the next settings page ([SettingsPage]), e.g. from a hit in the settings search: the page scrolls to the
 * row with the key [pending] and lights it up briefly.
 */
@Stable
class SettingsHighlight {
    /** Key of the row the opened page has yet to show; `null` when there is none. */
    var pending: Any? by mutableStateOf(null)
        private set

    fun request(key: Any?) {
        pending = key
    }

    /** The page has shown [key], or was left without having it; a newer request stays. */
    fun handled(key: Any) {
        if (pending == key) pending = null
    }
}

/** `null` where no page can be opened at a row (car, previews). */
val LocalSettingsHighlight = staticCompositionLocalOf<SettingsHighlight?> { null }

/** Scrolls [listState] to the requested row of [content]; the result is the key of the row to light up at the moment. */
@Composable
internal fun rememberLitRow(listState: LazyListState, content: LazyListScope.() -> Unit): State<Any?> {
    val lit: MutableState<Any?> = remember { mutableStateOf(null) }
    val highlight = LocalSettingsHighlight.current ?: return lit
    // Opened for this row, in contrast to the page before it, which may still be fading out and sees the request too.
    val openedFor = remember { highlight.pending }
    val wanted = highlight.pending ?: return lit
    // Rows above may only arrive with the data and push the wanted one down: then the page scrolls again.
    val index = KeyIndex(wanted).apply(content).found
    val above = with(LocalDensity.current) { SPACE_ABOVE.roundToPx() }
    LaunchedEffect(wanted, index) {
        if (index == null) return@LaunchedEffect
        listState.scrollToItem(index, scrollOffset = -above)
        lit.value = wanted
        delay(LIT_MILLIS)
        lit.value = null
        highlight.handled(wanted)
    }
    val responsible by rememberUpdatedState(index != null || wanted == openedFor)
    DisposableEffect(wanted) {
        onDispose {
            lit.value = null
            // A row that doesn't exist (any more) must not light up on a later page. Only the page it is meant for settles that:
            // the one before would take the request away from it.
            if (responsible) highlight.handled(wanted)
        }
    }
    return lit
}

/** Room for the group's header and the row before. */
private val SPACE_ABOVE = 96.dp

private const val LIT_MILLIS = 1600L

/** Runs a list's content without drawing it, to learn the position of the entry [key]. */
internal class KeyIndex(private val key: Any) : LazyListScope {
    var found: Int? = null
        private set
    private var count = 0

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key == this.key && found == null) found = count
        count++
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        if (key != null && found == null) found = (0 until count).firstOrNull { key(it) == this.key }?.let { this.count + it }
        this.count += count
    }

    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(Int) -> Unit) {
        count++
    }
}
