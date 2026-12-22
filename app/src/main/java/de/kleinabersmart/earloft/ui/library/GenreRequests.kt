package de.kleinabersmart.earloft.ui.library

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * "Open a genre" from anywhere (statistics, year review, search): there is no page of its own (`music_improvements.md` E5), the
 * library's "Genres" tab shows it with only this genre chosen. The request waits here until the library is shown and takes it.
 */
@Stable
class GenreRequests {
    /** The genre (one of its spellings) the library has yet to show; `null` when there is none. */
    var pending: String? by mutableStateOf(null)
        private set

    fun request(name: String) {
        pending = name
    }

    /** The library has shown [name]; a newer request stays. */
    fun handled(name: String) {
        if (pending == name) pending = null
    }
}
