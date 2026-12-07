package de.kleinabersmart.earloft.ui.components

import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * The app's list row: Material 3's classic list item (16 dp beside leading and trailing content, two-line rows at least 72 dp).
 *
 * Material3 1.5 deprecated this overload in favor of the expressive `ListItem(content = …)`, whose denser layout (12 dp gaps,
 * 56 dp two-line rows) would change every list in the app. All rows go through here, so the deprecation is suppressed in one
 * place and a later switch to the new list item happens here as well.
 */
@Suppress("DEPRECATION")
@Composable
fun ListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    overlineContent: @Composable (() -> Unit)? = null,
    supportingContent: @Composable (() -> Unit)? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
    colors: ListItemColors = ListItemDefaults.colors(),
    tonalElevation: Dp = ListItemDefaults.Elevation,
    shadowElevation: Dp = ListItemDefaults.Elevation,
) {
    androidx.compose.material3.ListItem(
        headlineContent = headlineContent,
        modifier = modifier,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = colors,
        tonalElevation = tonalElevation,
        shadowElevation = shadowElevation,
    )
}
