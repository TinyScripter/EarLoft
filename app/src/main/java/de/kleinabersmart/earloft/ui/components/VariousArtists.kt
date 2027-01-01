package de.kleinabersmart.earloft.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import de.kleinabersmart.earloft.R
import java.util.Locale

/**
 * The name of an album artist or artist as shown. The library stores the artist of a compilation in the language of the app at the time
 * it was read, and albums of several sources are matched by that name; so the stored name stays and only the shown one is translated.
 */
@Composable
fun artistLabel(name: String): String = if (isVariousArtists(name)) stringResource(R.string.various_artists) else name

/** [artistLabel] outside of a composition (notification, widget). */
fun Context.artistLabel(name: String): String = if (isVariousArtists(name)) getString(R.string.various_artists) else name

/** What TalkBack says for a cover without text below it. */
fun Modifier.albumDescription(title: String, artist: String): Modifier = semantics { contentDescription = "$title, $artist" }

internal fun isVariousArtists(name: String): Boolean = name.trim().lowercase(Locale.ROOT) in VARIOUS_ARTISTS

/** `various_artists` in every language of the app (checked by a test). */
private val VARIOUS_ARTISTS = setOf(
    "various artists",
    "různí interpreti",
    "forskellige kunstnere",
    "verschiedene künstler",
    "varios artistas",
    "useita artisteja",
    "artistes divers",
    "artisti vari",
    "ulike artister",
    "diverse artiesten",
    "różni wykonawcy",
    "vários artistas",
    "olika artister",
)
