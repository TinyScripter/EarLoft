package de.kleinabersmart.earloft.wear.sync

import com.google.android.gms.wearable.MessageClient
import de.kleinabersmart.earloft.core.model.WearSelectionKind
import de.kleinabersmart.earloft.core.wearsync.WearClearRequest
import de.kleinabersmart.earloft.core.wearsync.WearClearScope
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearPaths
import de.kleinabersmart.earloft.core.wearsync.WearSelectRequest
import de.kleinabersmart.earloft.core.wearsync.WearSelectSpokenRequest
import de.kleinabersmart.earloft.core.wearsync.sendPayload
import javax.inject.Inject
import javax.inject.Singleton

/** What became of a change of the selection asked of the phone ([PhoneSelections]). */
enum class SelectionChange {
    /** The phone got the request; the watch follows with its next manifest. */
    SENT,

    /** The phone is unreachable; nothing changed. */
    NO_PHONE,

    /**
     * A state from the phone is held ([RemovalGuard.isHolding]); nothing changed. The user first decides on the start screen
     * whether to delete what the phone removed (review6 XN15).
     */
    HELD,
}

/**
 * Changes from the watch what the phone selects for it ("On the watch" switch, Wear concept 17): album, playlist,
 * favorites, episode or book. The phone writes the selection and republishes the manifest; the watch applies it like
 * any selection. Every removal asked for here tells [RemovalGuard] first: the phone's answer then is no drop to hold, from
 * the storage screen as from the "On the watch" switches (review5 P1).
 *
 * While a state from the phone is held, nothing is sent ([SelectionChange.HELD]). The IDs on the watch come from the old manifest,
 * and on a new phone database the same ID can be another album (review6 X52). The other changes would not show either: the
 * phone's answer stays held like the rest until the user decides on the start screen, and a removal or "Remove all" took
 * effect only then, without a word (review6 XN15).
 */
@Singleton
class PhoneSelections @Inject constructor(
    private val messageClient: MessageClient,
    private val phoneConnection: PhoneConnection,
    private val removalGuard: RemovalGuard,
) {
    /** Selects or deselects an album, playlist or the favorites ([refId] `null`) on the phone. */
    suspend fun setSelected(kind: WearSelectionKind, refId: Long?, selected: Boolean): SelectionChange =
        send(removal = !selected, WearPaths.SELECT) { WearCodec.encode(WearSelectRequest(kind, refId, selected)) }

    /** Selects or deselects episode or book [bookId] (ID on the phone) for the watch. */
    suspend fun setSpokenSelected(bookId: Long, selected: Boolean): SelectionChange =
        send(removal = !selected, WearPaths.SELECT_SPOKEN) { WearCodec.encode(WearSelectSpokenRequest(bookId, selected)) }

    /**
     * Deselects an episode or book via server or subscription and identifier (storage view; the watch does not know the ID on the
     * phone).
     */
    suspend fun deselectSpoken(serverId: String, remoteId: String): SelectionChange =
        send(removal = true, WearPaths.SELECT_SPOKEN) {
            WearCodec.encode(WearSelectSpokenRequest(selected = false, serverId = serverId, remoteId = remoteId))
        }

    /** Removes all selections or those of one kind ([scope]) on the phone; the watch cleans up with the next manifest. */
    suspend fun clearSelections(scope: WearClearScope = WearClearScope.ALL): SelectionChange =
        send(removal = true, WearPaths.CLEAR_SELECTIONS) { WearCodec.encode(WearClearRequest(scope)) }

    private suspend fun send(removal: Boolean, path: String, payload: () -> ByteArray): SelectionChange {
        if (removalGuard.isHolding()) return SelectionChange.HELD
        val nodeId = phoneConnection.connectedPhoneNodeId() ?: return SelectionChange.NO_PHONE
        if (removal) removalGuard.expectRemoval()
        return if (messageClient.sendPayload(nodeId, path, payload())) SelectionChange.SENT else SelectionChange.NO_PHONE
    }
}
