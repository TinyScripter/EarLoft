package de.kleinabersmart.earloft.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified

/**
 * Size of the icons in rows and of Back; unspecified keeps Material's 24 dp. The car enlarges them to go with its larger text
 * (concept 18.4).
 */
val LocalIconSize = staticCompositionLocalOf { Dp.Unspecified }

/**
 * The app's list row: Material 3's expressive list item (Material3 1.5, `ListItem(content = …)`), with 12 dp beside leading and
 * trailing content (16 dp in the classic one); the row height still follows the content. All rows go through here, so the look
 * of every list is decided in one place.
 */
@Composable
fun ListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    overlineContent: @Composable (() -> Unit)? = null,
    supportingContent: @Composable (() -> Unit)? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
    colors: ListItemColors = ListItemDefaults.colors(),
) {
    val iconSize = LocalIconSize.current
    androidx.compose.material3.ListItem(
        // At least a touch target high: no change on the phone (rows are taller anyway), 76 dp in the car (minTouchSize).
        modifier = modifier.heightIn(min = minTouchSize()),
        leadingContent = if (leadingContent != null && iconSize.isSpecified) {
            // An icon fills the larger box; anything with its own fixed size (radio button) stays centered in it.
            { Box(Modifier.sizeIn(minWidth = iconSize, minHeight = iconSize), Alignment.Center, propagateMinConstraints = true) { leadingContent() } }
        } else {
            leadingContent
        },
        trailingContent = trailingContent,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        colors = colors,
        content = headlineContent,
    )
}
