package de.kleinabersmart.earloft.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.SpokenMode

/**
 * Opens the page with the switch of an area, at that switch (Appearance and sections). `null` if only one area
 * is enabled – it can't be disabled – or outside Home and Library.
 */
val LocalOpenAreaSettings = staticCompositionLocalOf<((SpokenMode) -> Unit)?> { null }

/** A way out of an empty area, as a button with [label]; [problem]: why it didn't work (permission refused). */
@Immutable
class EmptyAreaAction(val label: String, val problem: String? = null, val onClick: () -> Unit)

/**
 * Area without content: the hint [text], the ways to content ([actions]), below them the way to the setting that
 * hides [area] ([LocalOpenAreaSettings]).
 */
@Composable
fun EmptyAreaHint(
    area: SpokenMode,
    text: String,
    actions: List<EmptyAreaAction>,
    modifier: Modifier = Modifier,
) {
    val openAreaSettings = LocalOpenAreaSettings.current
    Column(modifier.fillMaxWidth().padding(24.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        actions.forEachIndexed { index, action ->
            FilledTonalButton(onClick = action.onClick, modifier = Modifier.padding(top = if (index == 0) 12.dp else 8.dp)) {
                Text(action.label)
            }
            action.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        if (openAreaSettings != null) {
            OutlinedButton(onClick = { openAreaSettings(area) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(hideAreaLabel(area)))
            }
        }
    }
}

/** "Hide music" etc. */
fun hideAreaLabel(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.area_hide_music
    SpokenMode.PODCASTS -> R.string.area_hide_podcasts
    SpokenMode.BOOKS -> R.string.area_hide_books
}

@Preview(showBackground = true)
@Composable
private fun EmptyAreaHintPreview() {
    EarLoftTheme {
        CompositionLocalProvider(LocalOpenAreaSettings provides {}) {
            EmptyAreaHint(
                area = SpokenMode.BOOKS,
                text = stringResource(R.string.spoken_no_server),
                actions = listOf(
                    EmptyAreaAction(stringResource(R.string.settings_local_books)) {},
                    EmptyAreaAction(stringResource(R.string.spoken_other_source)) {},
                ),
            )
        }
    }
}
