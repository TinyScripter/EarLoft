package de.kleinabersmart.earloft.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import de.kleinabersmart.earloft.core.model.SpokenPosition

/** The position a seek bar tells TalkBack ([SpokenPosition]). */
@Composable
internal fun rememberSpokenPosition(positionMs: Long, playing: Boolean, dragging: Boolean): Long =
    remember { SpokenPosition() }.next(positionMs, playing, dragging)
