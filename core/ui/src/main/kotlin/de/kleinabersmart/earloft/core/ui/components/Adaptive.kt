package de.kleinabersmart.earloft.core.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** From this width on, pages like album or playback use two columns (window class "expanded"). */
val TwoColumnMinWidth: Dp = 840.dp

/**
 * Limits settings and forms on wide windows to a readable width ([max]) and centers them,
 * so switches don't sit far away from their text. No effect on the phone and in a detail pane.
 */
fun Modifier.readableWidth(max: Dp = ReadableWidth): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max)

/** Default limit of [readableWidth]. */
val ReadableWidth: Dp = 720.dp

/**
 * Limit of the settings pages and forms shared with the car ([readableWidth]). The car's own settings use the whole screen,
 * so the car lifts it (concept 18.4); everywhere else it is [ReadableWidth].
 */
val LocalPageMaxWidth = staticCompositionLocalOf { ReadableWidth }

/** Material's minimum touch target. */
private val DefaultTouchTarget = 48.dp

/**
 * Smallest touch target of the screen: 48 dp on the phone, 76 dp in the car (design guidelines for custom screens). The car
 * sets it together with `LocalMinimumInteractiveComponentSize`, which Material lowers inside list rows.
 */
val LocalTouchTarget = staticCompositionLocalOf { DefaultTouchTarget }

/** Smallest height of a row the user taps ([LocalTouchTarget]). */
@Composable
fun minTouchSize(): Dp = LocalTouchTarget.current

/**
 * Lets taps hit a control anywhere in the space `minimumInteractiveComponentSize` reserves around it when the touch target is
 * larger than Material's (car): Compose extends hit areas only up to the view configuration's minimum touch target, 48 dp. The
 * car's theme sets it for its pages; a dialog's window resets it, so dialogs set it again ([AlertDialog]).
 */
@Composable
fun ProvideTouchTargets(content: @Composable () -> Unit) {
    val target = LocalTouchTarget.current
    val base = LocalViewConfiguration.current
    if (target <= DefaultTouchTarget || base.minimumTouchTargetSize.width >= target) {
        content()
    } else {
        val configuration = remember(base, target) { TouchTargetConfiguration(base, DpSize(target, target)) }
        CompositionLocalProvider(LocalViewConfiguration provides configuration, content = content)
    }
}

private class TouchTargetConfiguration(base: ViewConfiguration, override val minimumTouchTargetSize: DpSize) :
    ViewConfiguration by base

/**
 * Controls side by side at the end of a row: Material counts the row's padding into their touch target and lowers their
 * minimum size inside rows. That is enough on the phone; where the touch target is larger (car), each control gets the full
 * size again, otherwise two of them share one target's width.
 */
@Composable
fun FullTouchTargets(content: @Composable () -> Unit) {
    val full = LocalTouchTarget.current
    if (full > DefaultTouchTarget) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides full, content = content)
    } else {
        content()
    }
}

/** Height of a page's title bar: Material's 64 dp, or more where the touch target is larger (the car's Back, [minTouchSize]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun pageBarHeight(): Dp = maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, minTouchSize())

/**
 * Gives [content] the largest square that fits into the available space (at most [maxSide]) and centers it. A cover with
 * `aspectRatio` alone grows beyond the space when height is insufficient and then overlaps its neighbors.
 */
@Composable
fun FitSquare(modifier: Modifier = Modifier, maxSide: Dp = Dp.Infinity, content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        content(Modifier.size(minOf(maxWidth, maxHeight, maxSide)))
    }
}
