package de.kleinabersmart.earloft.core.data.podcast

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.data.backup.SettingsMerge
import de.kleinabersmart.earloft.core.data.spoken.BookKeyRenamer
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.model.BookKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.episodeQueueDataStore: DataStore<Preferences> by preferencesDataStore(name = "episode_queue")

/**
 * The lists of [EpisodeQueue] as book keys (`BookKeys.encode`). [arrived]: the entries of [order] that joined it on their own
 * ([EpisodeQueue.appendArrivals]) and haven't been touched by the user since; `null` from a version that didn't note them.
 * [arrangedAt]: when the user last changed the lists on this device, 0 if never; only read, [EpisodeQueue.replaceStoredLists]
 * leaves it alone.
 */
data class QueueLists(
    val order: List<String> = emptyList(),
    val hidden: List<String> = emptyList(),
    val recentHidden: List<String> = emptyList(),
    val recentCleared: List<String> = emptyList(),
    val arrived: List<String>? = emptyList(),
    val arrangedAt: Long = 0,
)

/**
 * The podcast queue is the "Continue listening" row (concept 12.5). This holds its order (episodes and books share the list, each
 * row reads only its own): for the podcasts the whole row, nothing appears there on its own. New episodes join its end when they
 * arrive ([appendArrivals]), started ones move to its front. Anyone changing the row uses `ContinueListening`; until 2026-12 the
 * row added the started and new episodes on its own ([materializeOnce] takes that over once).
 *
 * Each entry is stored as `(serverId, remoteId)` of the book instead of the `bookId`, which a new device assigns anew: the
 * file comes along with the backup (review K9), and its entries apply again as soon as a sync or scan has created the
 * episodes. Externally it stays with `bookId`s.
 *
 * What the user arranges stays (review7 O8, O6): only entries that arrived on their own and were left untouched since may leave
 * again when newer ones arrive ([KEY_ARRIVED]), and only the user's changes count as a newer state for the device sync
 * ([KEY_ARRANGED_AT]). Arrivals and episodes listened to elsewhere happen on every device by themselves.
 */
@Singleton
class EpisodeQueue @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val bookDao: BookDao,
) : BookKeyRenamer {
    private val migration = Mutex()
    private val materializing = Mutex()

    @Volatile
    private var migrated = false

    private val prefs: Flow<Preferences> = flow {
        migrateLegacyIds()
        emitAll(context.episodeQueueDataStore.data)
    }

    private val idsByKey: Flow<Map<String, Long>> =
        bookDao.observeBookRefs().map { refs -> refs.associate { key(it.serverId, it.remoteId) to it.bookId } }

    /** The order, the frontmost episode first. */
    val order: Flow<List<Long>> =
        combine(prefs, idsByKey) { prefs, ids -> prefs.read(KEY_ORDER).mapNotNull { ids[it] } }.distinctUntilChanged()

    /**
     * Episodes removed from the row by hand; they no longer appear until they are played or inserted again. "Recently added" on
     * Home leaves them out as well.
     */
    val hidden: Flow<Set<Long>> =
        combine(prefs, idsByKey) { prefs, ids -> prefs.read(KEY_HIDDEN).mapNotNullTo(HashSet()) { ids[it] } }.distinctUntilChanged()

    /** Episodes removed by hand from "Recently added" on Home; the order and [hidden] of this row stay as they are. */
    val recentHidden: Flow<Set<Long>> =
        combine(prefs, idsByKey) { prefs, ids -> prefs.read(KEY_RECENT_HIDDEN).mapNotNullTo(HashSet()) { ids[it] } }
            .distinctUntilChanged()

    /** Takes the episode out of "Recently added" (only there). The list keeps the newest [RECENT_HIDDEN_MAX] entries. */
    suspend fun hideFromRecent(bookId: Long) {
        val key = keysOf(listOf(bookId))[bookId] ?: return
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_RECENT_HIDDEN, ((prefs.read(KEY_RECENT_HIDDEN) - key) + key).takeLast(RECENT_HIDDEN_MAX))
            prefs.markArranged()
        }
    }

    /** Undoes [hideFromRecent]. */
    suspend fun unhideFromRecent(bookId: Long) {
        val key = keysOf(listOf(bookId))[bookId] ?: return
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_RECENT_HIDDEN, prefs.read(KEY_RECENT_HIDDEN) - key)
            prefs.markArranged()
        }
    }

    /**
     * "Clear" on the "Recently added" shelf: the episodes it could show at that moment; any other episode appears there again,
     * whatever its publication date. A date as the limit hid episodes that arrived later with an older date (review3 Q6).
     * Leaves "Continue listening" alone.
     */
    val recentCleared: Flow<Set<Long>> =
        combine(prefs, idsByKey) { prefs, ids -> prefs.read(KEY_RECENT_CLEARED).mapNotNullTo(HashSet()) { ids[it] } }
            .distinctUntilChanged()

    /** Replaces the episodes of the last clearing with [bookIds]: older ones have dropped out of the row's window by now. */
    suspend fun setRecentCleared(bookIds: Collection<Long>) {
        val keys = keysOf(bookIds.toList()).values.toList()
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_RECENT_CLEARED, keys)
            prefs.remove(LEGACY_RECENT_CLEARED)
            prefs.markArranged()
        }
    }

    /**
     * The IDs (guid) of the episodes of [feedId] in the order: the sync doesn't remove them, even if the
     * feed no longer lists them (review D23).
     */
    suspend fun queuedRemoteIds(feedId: String): List<String> {
        val prefix = key(feedId, "")
        return prefs.first().read(KEY_ORDER).filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
    }

    /** Puts the episode in first position (it was started). */
    suspend fun moveToFront(bookId: Long) = edit(bookId) { key, order -> listOf(key) + (order - key) }

    /**
     * Puts the episode in second position, behind the one currently playing; if it is already in the order, it stays where it is
     * (the user may have placed it there).
     */
    suspend fun insertSecond(bookId: Long) = edit(bookId) { key, order ->
        if (key in order) order else order.take(1) + key + order.drop(1)
    }

    /**
     * Puts the episode right behind [anchorId] ("Play next"), even if it is already elsewhere; [anchorId] is also
     * moved to the front if it wasn't in the order yet. Without [anchorId], in first position.
     */
    suspend fun insertAfter(bookId: Long, anchorId: Long?) {
        val keys = keysOf(listOfNotNull(bookId, anchorId))
        val key = keys[bookId] ?: return
        val anchor = anchorId?.let(keys::get)
        update(byUser = true, touched = listOfNotNull(key, anchor)) { order ->
            val rest = order - key
            when {
                anchor == null -> listOf(key) + rest
                anchor in rest -> rest.toMutableList().apply { add(indexOf(anchor) + 1, key) }
                else -> listOf(anchor, key) + rest
            }
        }
    }

    /** Appends the episode at the end (if it is already in the order, it stays in its place). */
    suspend fun append(bookId: Long) = edit(bookId) { key, order -> if (key in order) order else order + key }

    /**
     * New episodes [add] join the end, in this order (those already in the order stay in their place); of [drop], those that joined
     * on their own and weren't touched by the user since leave it, without counting as removed by hand (review7 O8: one the user
     * queued or moved stays). One step; not a change by the user.
     */
    suspend fun appendArrivals(add: List<Long>, drop: Collection<Long>) {
        val keys = keysOf(add + drop)
        val adding = add.mapNotNull { keys[it] }
        val dropping = drop.mapNotNullTo(HashSet()) { keys[it] } - adding.toSet()
        if (adding.isEmpty() && dropping.isEmpty()) return
        val hidden = prefs.first().read(KEY_HIDDEN).toSet()
        updateAll(byUser = false, arriving = adding.toSet()) { order, arrived ->
            val kept = order.filter { it !in dropping || it !in arrived }
            kept + adding.filter { it !in kept && it !in hidden }.distinct()
        }
    }

    /** The episodes that joined the queue on their own and weren't touched by the user since; see [appendArrivals]. */
    suspend fun arrived(): Set<Long> {
        val ids = idsByKey.first()
        return prefs.first().read(KEY_ARRIVED).mapNotNullTo(HashSet()) { ids[it] }
    }

    /**
     * Episodes listened to elsewhere: on the watch, on another device, in another app (gpodder) or imported from one. One listened
     * to after the frontmost episode of the row moves to the very front, as if started here; an older one that isn't in the row
     * joins its end, unless it was removed by hand. Played ones and books are left alone. Call after storing their progress.
     */
    suspend fun listenedElsewhere(bookIds: Collection<Long>) {
        val started = bookIds.distinct().mapNotNull { id ->
            val progress = bookDao.progress(id)?.takeIf { !it.finished && it.positionMs > 0 } ?: return@mapNotNull null
            if (bookDao.book(id)?.kind != BookKind.EPISODE) return@mapNotNull null
            id to progress.updatedAt
        }.sortedBy { it.second }
        if (started.isEmpty()) return
        val keys = keysOf(started.map { it.first })
        val front = order.first().firstOrNull { bookDao.book(it)?.kind == BookKind.EPISODE }
        var frontAt = front?.let { bookDao.progress(it)?.updatedAt } ?: Long.MIN_VALUE
        val hidden = prefs.first().read(KEY_HIDDEN).toSet()
        // Not a change by the user: every device moves them itself once it learns of the progress.
        update(byUser = false) { order ->
            var line = order
            for ((id, at) in started) {
                val key = keys[id] ?: continue
                if (at > frontAt) {
                    line = listOf(key) + (line - key)
                    frontAt = at
                } else if (key !in line && key !in hidden) {
                    line = line + key
                }
            }
            line
        }
    }

    /**
     * Until 2026-12 the row added the started and new episodes on its own behind the stored order. Once, [row] (that computed row,
     * from the stored order and the hidden episodes) becomes the stored order, so that nothing jumps or disappears with the update.
     * Books keep their places relative to each other.
     */
    suspend fun materializeOnce(row: suspend (order: List<Long>, hidden: Set<Long>) -> List<Long>) {
        if (materialized) return
        materializing.withLock {
            if (materialized) return
            migrateLegacyIds()
            if (context.episodeQueueDataStore.data.first()[KEY_MATERIALIZED] == true) {
                materialized = true
                return
            }
            val ids = row(order.first(), hidden.first())
            val keys = keysOf(ids)
            val line = ids.mapNotNull { keys[it] }.distinct()
            context.episodeQueueDataStore.edit { prefs ->
                prefs.write(KEY_ORDER, line + (prefs.read(KEY_ORDER) - line.toSet()))
                prefs[KEY_MATERIALIZED] = true
            }
            materialized = true
        }
    }

    @Volatile
    private var materialized = false

    /**
     * Gives up the place of an episode or book that is finished: it is not in the row, and "Add to queue" must put it at the end,
     * not back where it once was (review6 X48). Call this before it counts as open again.
     */
    suspend fun dropIfFinished(bookId: Long) {
        if (bookDao.progress(bookId)?.finished != true) return
        val key = keysOf(listOf(bookId))[bookId] ?: return
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs -> prefs.write(KEY_ORDER, prefs.read(KEY_ORDER) - key) }
    }

    /** Sets the entire order (editing the queue); the episodes in it are no longer hidden. */
    suspend fun setOrder(bookIds: List<Long>) {
        val keys = keysOf(bookIds)
        val ordered = bookIds.distinct().mapNotNull { keys[it] }
        update(byUser = true) { old -> ordered + (old - ordered.toSet()) }
    }

    /** The row was reordered: [bookIds] is its new order, [movedId] the moved episode (it is in the row afterwards). */
    suspend fun move(bookIds: List<Long>, movedId: Long) {
        val keys = keysOf(bookIds)
        val line = bookIds.distinct().mapNotNull { keys[it] }
        val moved = keys[movedId] ?: return
        update(byUser = true, touched = listOf(moved)) { old -> line + (old - line.toSet()) }
    }

    /** Removes the episode from the row by hand: it doesn't come back on its own ([hidden]). */
    suspend fun remove(bookId: Long) {
        val key = keysOf(listOf(bookId))[bookId] ?: return
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_ORDER, prefs.read(KEY_ORDER) - key)
            prefs.write(KEY_ARRIVED, prefs.read(KEY_ARRIVED) - key)
            val hidden = prefs.read(KEY_HIDDEN)
            if (key !in hidden) prefs.write(KEY_HIDDEN, hidden + key)
            prefs.markArranged()
        }
    }

    /** Removes the episodes from the row, like [remove] for each, in one step. */
    suspend fun removeAll(bookIds: List<Long>) {
        val keys = keysOf(bookIds).values.toSet()
        if (keys.isEmpty()) return
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_ORDER, prefs.read(KEY_ORDER).filter { it !in keys })
            prefs.write(KEY_ARRIVED, prefs.read(KEY_ARRIVED).filter { it !in keys })
            val hidden = prefs.read(KEY_HIDDEN)
            prefs.write(KEY_HIDDEN, hidden + (keys - hidden.toSet()))
            prefs.markArranged()
        }
    }

    /** The stored lists as book keys (`BookKeys`), including entries whose episode doesn't exist (yet); for the device sync. */
    suspend fun storedLists(): QueueLists {
        val prefs = prefs.first()
        return QueueLists(
            prefs.read(KEY_ORDER),
            prefs.read(KEY_HIDDEN),
            prefs.read(KEY_RECENT_HIDDEN),
            prefs.read(KEY_RECENT_CLEARED),
            prefs.read(KEY_ARRIVED),
            prefs[KEY_ARRANGED_AT] ?: 0,
        )
    }

    /**
     * Replaces the stored lists (device sync: a newer state of another device). Not a change by the user here; [QueueLists.arrived]
     * `null` keeps the arrived entries of this device that are still in the order. [arrangedAt] replaces the time of the user's last
     * change (0: never), `null` keeps it.
     */
    suspend fun replaceStoredLists(lists: QueueLists, arrangedAt: Long? = null) {
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_ORDER, lists.order)
            prefs.write(KEY_HIDDEN, lists.hidden)
            prefs.write(KEY_RECENT_HIDDEN, lists.recentHidden)
            prefs.write(KEY_RECENT_CLEARED, lists.recentCleared)
            val order = lists.order.toSet()
            prefs.write(KEY_ARRIVED, (lists.arrived ?: prefs.read(KEY_ARRIVED)).filter { it in order }.distinct())
            arrangedAt?.let { prefs[KEY_ARRANGED_AT] = it }
            prefs.remove(LEGACY_RECENT_CLEARED)
        }
    }

    override suspend fun renameBookKeys(renames: Map<String, String>) {
        migrateLegacyIds()
        context.episodeQueueDataStore.edit { prefs ->
            prefs.write(KEY_ORDER, prefs.read(KEY_ORDER).map { renames[it] ?: it })
            prefs.write(KEY_HIDDEN, prefs.read(KEY_HIDDEN).map { renames[it] ?: it })
            prefs.write(KEY_RECENT_HIDDEN, prefs.read(KEY_RECENT_HIDDEN).map { renames[it] ?: it })
            prefs.write(KEY_RECENT_CLEARED, prefs.read(KEY_RECENT_CLEARED).map { renames[it] ?: it })
            prefs.write(KEY_ARRIVED, prefs.read(KEY_ARRIVED).map { renames[it] ?: it })
        }
    }

    /** A change of the user to the episode. */
    private suspend fun edit(bookId: Long, change: (key: String, order: List<String>) -> List<String>) {
        val key = keysOf(listOf(bookId))[bookId] ?: return
        update(byUser = true, touched = listOf(key)) { order -> change(key, order) }
    }

    private suspend fun update(byUser: Boolean, touched: Collection<String> = emptyList(), change: (List<String>) -> List<String>) =
        updateAll(byUser, touched) { order, _ -> change(order) }

    /**
     * Changes the order; the episodes in it are no longer hidden afterwards. Finished ones lose their place first: they are not in
     * the row anyway, and otherwise the list would hold every episode and book ever started (review6 X48). Entries whose episode is
     * not here (yet) stay. [change] gets the order and the entries that arrived on their own. Of [arriving], those it adds count as
     * arrived; [touched] no longer do. [byUser]: the user made the change ([KEY_ARRANGED_AT]).
     */
    private suspend fun updateAll(
        byUser: Boolean,
        touched: Collection<String> = emptyList(),
        arriving: Set<String> = emptySet(),
        change: (order: List<String>, arrived: Set<String>) -> List<String>,
    ) {
        migrateLegacyIds()
        val finished = keysOf(bookDao.finishedBookIds()).values.toSet()
        context.episodeQueueDataStore.edit { prefs ->
            val before = prefs.read(KEY_ORDER).filter { it !in finished }
            val arrived = prefs.read(KEY_ARRIVED).toSet()
            prefs.write(KEY_ORDER, change(before, arrived))
            // The changed episode is now back in the row; all others keep their state.
            val keys = prefs.read(KEY_ORDER).toSet()
            prefs.write(KEY_HIDDEN, prefs.read(KEY_HIDDEN).filter { it !in keys })
            val added = keys.filter { it in arriving } - before.toSet()
            prefs.write(KEY_ARRIVED, (arrived + added).filter { it in keys && it !in touched })
            if (byUser) prefs.markArranged()
        }
    }

    private fun MutablePreferences.markArranged() {
        this[KEY_ARRANGED_AT] = System.currentTimeMillis()
    }

    private suspend fun keysOf(bookIds: List<Long>): Map<Long, String> =
        bookIds.distinct().chunked(MAX_ARGS).flatMap { bookDao.bookRefsOf(it) }.associate { it.bookId to key(it.serverId, it.remoteId) }

    /**
     * Earlier versions stored `bookId`s; they are rewritten to keys once. If this installation created the
     * database itself, the file came with a backup and its IDs belong to another device: discard.
     */
    private suspend fun migrateLegacyIds() {
        if (migrated) return
        migration.withLock {
            if (migrated) return
            val stored = context.episodeQueueDataStore.data.first()
            if (LEGACY_ORDER in stored || LEGACY_HIDDEN in stored) {
                val order = stored.readLegacy(LEGACY_ORDER)
                val hidden = stored.readLegacy(LEGACY_HIDDEN)
                // The query opens the database; only then is it known whether it was just created.
                val keys = keysOf(order + hidden).takeUnless { EarLoftDatabase.createdOnThisInstall(context) }.orEmpty()
                context.episodeQueueDataStore.edit { prefs ->
                    prefs.write(KEY_ORDER, order.mapNotNull { keys[it] })
                    prefs.write(KEY_HIDDEN, hidden.mapNotNull { keys[it] })
                    prefs.remove(LEGACY_ORDER)
                    prefs.remove(LEGACY_HIDDEN)
                }
            }
            migrated = true
        }
    }

    private fun Preferences.read(key: Preferences.Key<String>): List<String> =
        this[key].orEmpty().split(ENTRY_SEPARATOR).filter { it.isNotEmpty() }

    private fun MutablePreferences.write(key: Preferences.Key<String>, keys: List<String>) {
        this[key] = keys.joinToString(ENTRY_SEPARATOR)
    }

    private fun Preferences.readLegacy(key: Preferences.Key<String>): List<Long> =
        this[key].orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    companion object {
        private val KEY_ORDER = stringPreferencesKey("order_keys")
        private val KEY_HIDDEN = stringPreferencesKey("hidden_keys")
        private val KEY_RECENT_HIDDEN = stringPreferencesKey("recent_hidden_keys")
        private val KEY_RECENT_CLEARED = stringPreferencesKey("recent_cleared_keys")

        /** The entries of [KEY_ORDER] that joined on their own and weren't touched by the user since ([appendArrivals]). */
        private val KEY_ARRIVED = stringPreferencesKey("arrived_keys")

        /** When the user last changed the lists on this device; the device sync's time of the queue. */
        private val KEY_ARRANGED_AT = longPreferencesKey("arranged_at")

        /** The computed row of earlier versions has been taken over into [KEY_ORDER] ([materializeOnce]). */
        private val KEY_MATERIALIZED = booleanPreferencesKey("materialized")

        /** Publication time up to which "Clear" hid episodes, before [KEY_RECENT_CLEARED]; no longer read. */
        private val LEGACY_RECENT_CLEARED = longPreferencesKey("recent_cleared_until")

        /** The row only shows the last 30 days; older removals no longer matter, so the list doesn't grow forever. */
        private const val RECENT_HIDDEN_MAX = 200
        private val LEGACY_ORDER = stringPreferencesKey("order")
        private val LEGACY_HIDDEN = stringPreferencesKey("hidden")

        /** Control character that occurs neither in a guid (XML) nor in a path or a server ID. */
        private const val ENTRY_SEPARATOR = "\u001E"
        private const val MAX_ARGS = 500

        private fun key(serverId: String, remoteId: String) = BookKeys.encode(serverId, remoteId)

        /**
         * When restoring a backup: local order and hidden entries first, then the missing backed-up ones, with
         * the local IDs of their servers and subscriptions.
         */
        internal val BACKUP_MERGES: Map<String, SettingsMerge> = listOf(KEY_ORDER, KEY_HIDDEN, KEY_RECENT_HIDDEN, KEY_RECENT_CLEARED, KEY_ARRIVED).associate { preference ->
            preference.name to SettingsMerge { current, saved, ids ->
                fun split(value: Any?) = (value as? String).orEmpty().split(ENTRY_SEPARATOR).filter { it.isNotEmpty() }
                val here = split(current)
                val known = here.toSet()
                val added = split(saved).map { entry ->
                    val serverId = entry.substringBefore(BookKeys.SEPARATOR)
                    ids[serverId]?.let { it + entry.removePrefix(serverId) } ?: entry
                }.filter { it !in known }
                (here + added).distinct().joinToString(ENTRY_SEPARATOR)
            }
        }
    }
}
