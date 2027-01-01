package de.kleinabersmart.earloft.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The song in the player, playing or paused (`null` inside: none, or a book or episode), for the mark in every song row. The state
 * itself is handed down, so a song change recomposes only the two rows concerned. `null` (preview, tests): no marks.
 */
val LocalCurrentSongId = staticCompositionLocalOf<State<Long?>?> { null }

@Composable
fun isCurrentSong(songId: Long): Boolean {
    val current = LocalCurrentSongId.current ?: return false
    val marked = remember(current, songId) { derivedStateOf { current.value == songId } }
    return marked.value
}

/** Before the title of the song in the player; TalkBack reads it with the row. */
@Composable
fun CurrentSongMark(modifier: Modifier = Modifier) {
    Icon(
        painterResource(DesignR.drawable.ic_equalizer),
        contentDescription = stringResource(R.string.song_current),
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(18.dp),
    )
}
