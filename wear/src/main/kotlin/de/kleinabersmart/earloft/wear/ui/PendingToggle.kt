package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.wear.sync.SelectionChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A switch whose state the phone confirms (what goes onto the watch): after a tap the desired state shows ([pending]) until the
 * phone's manifest confirms it ([confirmed]) or [TIMEOUT_MS] passes, otherwise the button would jump back until the next
 * manifest; a request that changed nothing shows why ([refused]). Shared by selections and books (review2 J96).
 */
internal class PendingToggle(private val scope: CoroutineScope) {
    private val _pending = MutableStateFlow<Boolean?>(null)
    val pending: StateFlow<Boolean?> = _pending.asStateFlow()

    private val _refused = MutableStateFlow<SelectionChange?>(null)

    /** Why the last request changed nothing ([SelectionChange.NO_PHONE] or [SelectionChange.HELD]); `null` if it was sent. */
    val refused: StateFlow<SelectionChange?> = _refused.asStateFlow()

    private var timeout: Job? = null

    /** The phone reports [state]: the desired state has arrived once both agree. */
    fun confirmed(state: Boolean) {
        if (_pending.value == state) _pending.value = null
    }

    /** Shows [selected] at once and asks the phone via [send]; anything but [SelectionChange.SENT] is shown as [refused]. */
    fun request(selected: Boolean, send: suspend (Boolean) -> SelectionChange) {
        scope.launch {
            _refused.value = null
            _pending.value = selected
            val change = send(selected)
            if (change != SelectionChange.SENT) {
                _pending.value = null
                _refused.value = change
                return@launch
            }
            timeout?.cancel()
            timeout = launch {
                delay(TIMEOUT_MS)
                _pending.value = null
            }
        }
    }

    private companion object {
        /** Generous: the phone sends the episode manifest only after 2 s of quiet, and the watch creates the entries after that. */
        const val TIMEOUT_MS = 20_000L
    }
}
