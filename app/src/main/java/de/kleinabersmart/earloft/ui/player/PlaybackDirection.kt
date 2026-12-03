package de.kleinabersmart.earloft.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * Playback controls, seek bars and progress bars stay left to right in right-to-left languages too: they follow the direction
 * of time, not of reading (Material, bidirectionality: media controls and media progress are not mirrored). Everything around
 * them (cover, titles, the other buttons) mirrors as usual.
 */
@Composable
internal fun PlaybackLeftToRight(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}
