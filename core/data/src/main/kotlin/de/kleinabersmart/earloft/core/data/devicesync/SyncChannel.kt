package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity

/** What a channel brought back from its server ([SyncChannel.pull]), and its state for the next exchange. */
class ChannelPull(val records: List<SyncRecord>, val state: String)

/**
 * A way to exchange states with other devices and apps (`sync_konzept.md` 2.6): a file in Google Drive (everything), a
 * gpodder server (subscriptions and episode progress). A channel keeps its own resume state as text (`sync_cursors.state`); the
 * [SyncEngine] keeps the rest.
 */
interface SyncChannel {
    /** Stored in `sync_cursors` and as `origin` of what comes from it; never change it. */
    val id: String

    /** Whether it is connected (an account is set up). */
    suspend fun isConnected(): Boolean

    /**
     * Whether [push] publishes the whole ledger rather than what changed (the Drive file). Own tombstones the other channels have
     * sent already are then dropped before its first exchange ([SyncLedger.dropOwnTombstonesLocked]); a channel that only sends
     * changes keeps them out by itself, since nothing is removed in a first exchange.
     */
    val carriesWholeLedger: Boolean get() = false

    /**
     * Whether what carries this channel's [id] as origin came from the account connected now, also in a first exchange: then it isn't
     * sent back to it. Otherwise a first exchange sends it all, the account may be another one (review6 X18).
     */
    suspend fun broughtOwnOrigin(): Boolean = false

    /**
     * Sends the states of this device and of other channels that changed since the last exchange. A channel takes the kinds it can
     * carry and skips the others. [firstSync]: the first exchange since connecting; then nothing is removed on the other side.
     * @return the new state.
     */
    suspend fun push(records: List<SyncRecordEntity>, state: String, firstSync: Boolean): String

    /** What the other side has; [firstSync] as with [push]. */
    suspend fun pull(state: String, firstSync: Boolean): ChannelPull

    /**
     * After the pulled states were applied: what could not be assigned before may fit now (a subscription arrived with its
     * episodes). Empty by default.
     */
    suspend fun afterApply(state: String): ChannelPull = ChannelPull(emptyList(), state)
}
