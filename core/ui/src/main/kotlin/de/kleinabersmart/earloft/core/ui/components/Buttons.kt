package de.kleinabersmart.earloft.core.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * `true` for a detail page that sits directly next to its list: "Back" closes the right pane there,
 * so [BackButton] shows an ✕ instead of the arrow.
 */
val LocalClosesDetailPane = staticCompositionLocalOf { false }

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        // Next to the list, "Back" only closes the pane – then ✕ instead of an arrow.
        if (LocalClosesDetailPane.current) {
            Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.action_close_pane))
        } else {
            Icon(painterResource(DesignR.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
        }
    }
}

/**
 * Confirm button of a dialog whose action deletes, removes or resets something: in the error color, the same in every such
 * dialog of the app.
 */
@Composable
fun DestructiveTextButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        content = content,
    )
}
