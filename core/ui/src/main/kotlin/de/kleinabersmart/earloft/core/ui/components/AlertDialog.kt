package de.kleinabersmart.earloft.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties

/**
 * Material's alert dialog for the pages shared with the car: a dialog is its own window, whose root resets the touch
 * configuration, so its slots get the screen's touch targets again ([ProvideTouchTargets]; 76 dp in the car, unchanged on the
 * phone).
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { ProvideTouchTargets(confirmButton) },
        modifier = modifier,
        dismissButton = dismissButton?.let { { ProvideTouchTargets(it) } },
        title = title,
        text = text?.let { { ProvideTouchTargets(it) } },
        properties = properties,
    )
}
