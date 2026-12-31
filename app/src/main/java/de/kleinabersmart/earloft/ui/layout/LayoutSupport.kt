package de.kleinabersmart.earloft.ui.layout

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import kotlinx.coroutines.delay

/**
 * Pager over the library's [tabs]. The shown tab is remembered by its name, not by its page: if the user reorders the tabs or
 * hides another one, it stays; if it is hidden itself, the first one takes its place.
 */
@Composable
fun <T : LayoutEntry> rememberTabPagerState(tabs: List<T>): PagerState {
    var shown by rememberSaveable { mutableStateOf(tabs.first().name) }
    val state = remember(tabs) {
        PagerState(currentPage = tabs.indexOfFirst { it.name == shown }.coerceAtLeast(0)) { tabs.size }
    }
    LaunchedEffect(state) { snapshotFlow { state.settledPage }.collect { page -> tabs.getOrNull(page)?.let { shown = it.name } } }
    return state
}

/**
 * Key of a page of [rememberTabPagerState]. If a tab disappears while the library is shown (customized beside it, a hidden tab
 * shown for once), the previous pager state still asks for its page once; that must not fail.
 */
fun List<LayoutEntry>.pageKey(page: Int): Any = getOrNull(page)?.name ?: page

/**
 * Long press that opens the page for customizing ([LocalCustomizeLayout]), on a shelf title or a tab. It works beside a click of the
 * element itself: after the long press the rest of the gesture is consumed, so releasing doesn't click. Without [onCustomize] nothing.
 */
@Composable
fun Modifier.customizeOnLongPress(onCustomize: (() -> Unit)?): Modifier {
    if (onCustomize == null) return this
    val current by rememberUpdatedState(onCustomize)
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.customize_action)
    return semantics {
        onLongClick(label) {
            current()
            true
        }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            current()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

/** On Home when none of the shown shelves has anything in it: says so and leads to the page for customizing. */
@Composable
fun NothingShownHint(modifier: Modifier = Modifier) {
    val customize = LocalCustomizeLayout.current
    // The shelves arrive one after the other: not before they had time to.
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SHELVES_SETTLE_MS)
        waited = true
    }
    if (!waited) return
    Column(modifier.fillMaxWidth().padding(24.dp)) {
        Text(stringResource(R.string.customize_nothing_shown), style = MaterialTheme.typography.bodyLarge)
        if (customize != null) {
            FilledTonalButton(onClick = customize, modifier = Modifier.padding(top = 12.dp)) { Text(stringResource(R.string.customize_action)) }
        }
    }
}

private const val SHELVES_SETTLE_MS = 600L
