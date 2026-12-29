package de.kleinabersmart.earloft.core.playback

import android.content.res.Resources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A title could not be played, also not on the second try ([SourceErrorRecovery]).
 * [unreachable]: its server didn't answer (or there is no network), as opposed to a missing or broken file.
 * [stopped]: playback stands at this title; otherwise it went on with another one.
 */
data class PlaybackFailure(val title: String, val unreachable: Boolean, val stopped: Boolean) {

    /** The text for the user, also shown in the car. */
    fun message(resources: Resources): String =
        resources.getString(if (unreachable) R.string.playback_failed_unreachable else R.string.playback_failed, title)
}

/**
 * The last title that could not be played, from the playback service to the screens (one process; review12 R12-16). It waits here until
 * a screen has shown it ([onShown]): whoever finds the playback stopped later learns why. Once something plays it is outdated.
 */
@Singleton
class PlaybackFailures @Inject constructor() {
    private val _latest = MutableStateFlow<PlaybackFailure?>(null)

    val latest: StateFlow<PlaybackFailure?> = _latest.asStateFlow()

    fun post(failure: PlaybackFailure) {
        _latest.value = failure
    }

    /** [failure] was shown; a newer one stays. */
    fun onShown(failure: PlaybackFailure) {
        _latest.compareAndSet(failure, null)
    }

    /** Something plays: what failed before no longer matters. */
    fun clear() {
        _latest.value = null
    }
}
