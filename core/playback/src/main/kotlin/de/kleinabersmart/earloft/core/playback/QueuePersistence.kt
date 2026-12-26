package de.kleinabersmart.earloft.core.playback

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.repository.PlaybackStateRepository
import de.kleinabersmart.earloft.core.data.spoken.BookKeyRenamer
import de.kleinabersmart.earloft.core.data.spoken.BookKeys
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

private val Context.playbackDataStore: DataStore<Preferences> by preferencesDataStore(name = "playback_state")

/** Saved queue including position, e.g. for resuming after a restart. */
data class RestoredQueue(
    val items: List<MediaItem>,
    val startIndex: Int,
    val startPositionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

/**
 * The saved music queue [saved] with [songIds] in it: with [next] right after the saved title
 * ([savedIndex]), otherwise at the end; if it is empty, just [songIds].
 *
 * A saved index beyond the end: the saved title was deleted from the end of the queue, which leaves no gap there. Its place
 * stays a gap ([PlaybackStateRepository.QUEUE_GAP]), otherwise a new song took it over and started at the old title's
 * position (review3 Q2).
 */
internal fun insertIntoSavedQueue(saved: List<Long>, savedIndex: Int, songIds: List<Long>, next: Boolean): List<Long> =
    insertIntoSavedQueueLimited(saved, savedIndex, songIds, next).ids

/** [ids]: the saved queue after [insertIntoSavedQueueLimited]; [notice]: how many went in and how many left its end. */
internal data class SavedInsert(val ids: List<Long>, val notice: QueueLimitNotice)

/**
 * [insertIntoSavedQueue] within [MAX_MUSIC_QUEUE] titles from the saved one on, which is what resuming the music brings back
 * (review7 O3): at the end only what still fits, right after the saved title everything, and the end of the queue makes room.
 */
internal fun insertIntoSavedQueueLimited(
    saved: List<Long>,
    savedIndex: Int,
    songIds: List<Long>,
    next: Boolean,
    max: Int = MAX_MUSIC_QUEUE,
): SavedInsert {
    if (saved.isEmpty()) return songIds.take(max).let { SavedInsert(it, QueueLimitNotice(it.size, songIds.size)) }
    val base = if (savedIndex > saved.lastIndex) saved + List(savedIndex - saved.lastIndex) { PlaybackStateRepository.QUEUE_GAP } else saved
    val current = savedIndex.coerceIn(0, base.lastIndex)
    // The saved title and the ones after it that resuming brings back.
    val end = current + max
    if (!next) {
        val added = songIds.take((end - base.size).coerceAtLeast(0))
        return SavedInsert(base + added, QueueLimitNotice(added.size, songIds.size))
    }
    val added = songIds.take(max - 1)
    val all = base.take(current + 1) + added + base.drop(current + 1)
    val kept = if (all.size > end && base.size <= end) all.take(end) else all
    return SavedInsert(kept, QueueLimitNotice(added.size, songIds.size, displaced = all.size - kept.size))
}

/**
 * The saved queue from [songs] with the title at [savedIndex], limited like [QueuePersistence.restore] (index and at most
 * [MAX_MUSIC_QUEUE] titles); `null` if empty.
 */
internal fun savedMusicQueueOf(songs: List<Song>, savedIndex: Int, shuffleOrder: IntArray? = null): SavedMusicQueue? {
    if (songs.isEmpty()) return null
    val queue = limitQueue(songs, savedIndex.coerceIn(0, songs.lastIndex), reserve = 0)
    val entries = queue.items.map { QueueEntry(songId = it.id, title = it.title, artist = it.artist, albumId = it.albumId, albumTitle = it.albumTitle) }
    // The order belongs to the saved list; once the limit cut it, it no longer fits.
    val order = shuffleOrder?.takeIf { it.size == entries.size && queue.items.size == songs.size }?.toList()
    return SavedMusicQueue(entries, queue.startIndex, order)
}

/** The playback order of the shuffled [timeline] as indices, first to last; `null` if it is empty or doesn't reach every title. */
internal fun shuffledOrderOf(timeline: Timeline): IntArray? {
    val count = timeline.windowCount
    if (count == 0) return null
    val order = IntArray(count)
    var size = 0
    var index = timeline.getFirstWindowIndex(true)
    while (index != C.INDEX_UNSET && size < count) {
        order[size++] = index
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
    }
    return order.takeIf { size == count }
}

/**
 * When the music queue must be saved ([QueuePersistence.saveQueueDebounced]): on every playlist change, and with shuffle when
 * only the play order changed (dragging in the queue shown in play order, shuffle turned on in the middle of a queue). Behind
 * the phone's cast-capable player (a `SimpleBasePlayer`) such a change arrives as `TIMELINE_CHANGE_REASON_SOURCE_UPDATE`,
 * like every duration that becomes known, so the order is compared with the one saved last.
 */
internal class QueueSaveTrigger {
    private var savedOrder: IntArray? = null

    fun shouldSave(timeline: Timeline, reason: Int, shuffle: Boolean): Boolean {
        val order = if (shuffle) shuffledOrderOf(timeline) else null
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && (order == null || order.contentEquals(savedOrder))) {
            return false
        }
        savedOrder = order
        return true
    }
}

/** A saved shuffle order ([encodeShuffleOrder]) for a queue of [size] titles; `null` if it isn't one (each index once). */
internal fun decodeShuffleOrder(text: String?, size: Int): IntArray? {
    if (text.isNullOrEmpty() || size <= 0) return null
    val order = text.split(',').map { it.toIntOrNull() ?: return null }.toIntArray()
    if (order.size != size) return null
    val seen = BooleanArray(size)
    for (index in order) {
        if (index !in 0 until size || seen[index]) return null
        seen[index] = true
    }
    return order
}

internal fun encodeShuffleOrder(order: IntArray): String = order.joinToString(",")

/** Where a restored queue starts: [index] in the songs still there; [sameSong]: the saved title itself is still there. */
internal data class RestoredStart(val index: Int, val sameSong: Boolean)

/**
 * The start of the saved queue [savedIds] at [savedIndex] once the songs not [present] any more are left out: the saved
 * title, or if it was removed the one after it (from its start), at the end the last one.
 *
 * An index beyond the end counts as a removed title: songs deleted from the end of the queue leave no gap there, and the
 * last remaining song must not start at the deleted one's position (review3 Q2).
 */
internal fun restoredStart(savedIds: List<Long>, present: Set<Long>, savedIndex: Int): RestoredStart {
    val index = savedIndex.coerceAtLeast(0)
    val remaining = savedIds.count { it in present }
    val before = savedIds.take(index).count { it in present }
    val sameSong = savedIds.getOrNull(index)?.let { it in present } == true
    return RestoredStart(before.coerceAtMost((remaining - 1).coerceAtLeast(0)), sameSong && before < remaining)
}

/**
 * Position of [songId] in the saved queue [songIds]: the first occurrence from [near] (the previously saved
 * title), otherwise the closest one before it; `null` if the song isn't in it. That way a song enqueued twice hits the
 * position where playback currently is.
 */
internal fun indexOfSong(songIds: List<Long>, songId: Long, near: Int): Int? {
    val from = near.coerceIn(0, (songIds.size - 1).coerceAtLeast(0))
    for (i in from until songIds.size) if (songIds[i] == songId) return i
    for (i in from - 1 downTo 0) if (songIds[i] == songId) return i
    return null
}

/** Saves the queue (Room) and position/modes (DataStore) – concept 5.5. */
@Singleton
class QueuePersistence internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val playbackStateRepository: PlaybackStateRepository,
    private val libraryRepository: LibraryRepository,
    private val bookKeys: BookKeys,
) : BookKeyRenamer {
    @Inject constructor(
        @ApplicationContext context: Context,
        playbackStateRepository: PlaybackStateRepository,
        libraryRepository: LibraryRepository,
        bookKeys: BookKeys,
    ) : this(context.playbackDataStore, playbackStateRepository, libraryRepository, bookKeys)

    private var queueSaveJob: Job? = null

    /** The queue [saveQueueDebounced] is about to save; [addToSavedQueue] writes it first instead of being overwritten by it. */
    private val pendingQueue = AtomicReference<PendingQueue?>(null)

    /** Counts the writes of the music's position, so a pending queue knows whether its index is still the newest. */
    private val positionWrites = AtomicInteger()

    /**
     * [songIds] to save; [index]: the current title in them when they were read, `null` if the caller saves it itself; [writes]:
     * [positionWrites] at that moment.
     */
    private class PendingQueue(val songIds: List<Long>, val index: Int?, val writes: Int, val shuffleOrder: IntArray? = null)

    /** The order of the queue [restore] loaded last, until the player takes it ([takeRestoredOrder]). */
    private class RestoredOrder(val songIds: List<Long>, val startIndex: Int, val order: IntArray)

    private val restoredOrder = AtomicReference<RestoredOrder?>(null)

    /** Read-modify-write of the saved queue ([addToSavedQueue]) and the delayed save must not interleave. */
    private val queueLock = Mutex()

    /**
     * Must be called on the player thread; reads the state there and saves asynchronously. The current title's index goes along:
     * titles removed before it (played ones beyond the limit, a removed title) move it, and nothing else saves it until the next
     * title or pause; a process ended meanwhile started a different song at the old title's position (review7 O2).
     */
    fun saveQueueDebounced(player: Player, scope: CoroutineScope) {
        val songIds = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).songId }
        val index = player.currentMediaItemIndex.takeIf { player.currentMediaItem?.songId != null && songIds.size == player.mediaItemCount }
        // With shuffle the order too (it changes the timeline as well): after a restart the titles played in it stay played.
        val order = if (player.shuffleModeEnabled && songIds.size == player.mediaItemCount) shuffledOrderOf(player.currentTimeline) else null
        pendingQueue.set(PendingQueue(songIds, index, positionWrites.get(), order?.takeIf { it.size == songIds.size }))
        queueSaveJob?.cancel()
        queueSaveJob = scope.launch {
            delay(QUEUE_SAVE_DELAY_MS)
            queueLock.withLock { savePendingQueue() }
        }
    }

    /** Under [queueLock]. The index of the pending queue only if no position was saved since it was read: that one is newer. */
    private suspend fun savePendingQueue() {
        val pending = pendingQueue.getAndSet(null) ?: return
        playbackStateRepository.saveQueue(pending.songIds)
        dataStore.edit {
            val order = pending.shuffleOrder
            if (order == null) {
                it.remove(KEY_SHUFFLE_ORDER)
                it.remove(KEY_SHUFFLE_ORDER_OF)
            } else {
                it[KEY_SHUFFLE_ORDER] = encodeShuffleOrder(order)
                it[KEY_SHUFFLE_ORDER_OF] = pending.songIds.hashCode()
            }
        }
        val index = pending.index ?: return
        if (positionWrites.get() == pending.writes) dataStore.edit { it[KEY_INDEX] = index }
    }

    fun savePosition(player: Player, scope: CoroutineScope) {
        // Played to the end: restored at the title's end, "Play" would end again immediately.
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        saveMusicPosition(player.currentMediaItemIndex, position, player.shuffleModeEnabled, player.repeatMode, scope)
    }

    /**
     * While casting: the cast player only holds a window of the queue (reserve, removed played titles) and knows
     * no shuffle. That's why the queue is saved from the whole queue ([saveRemoteQueue]) and the modes from the phone stay
     * saved; here only the current song ([songId], looked up in the saved queue) and its position are taken over. If it
     * isn't in it, everything stays as it is.
     */
    fun saveRemotePosition(songId: Long, position: Long, scope: CoroutineScope) {
        positionWrites.incrementAndGet()
        scope.launch {
            // After a queue saved by [saveRemoteQueue], not in the one it replaces.
            queueLock.withLock {
                val saved = playbackStateRepository.loadQueue()
                val prefs = dataStore.data.first()
                val index = indexOfSong(saved, songId, near = prefs[KEY_INDEX] ?: 0) ?: return@launch
                dataStore.edit {
                    it[KEY_INDEX] = index
                    it[KEY_POSITION] = position
                }
            }
        }
    }

    /**
     * While casting: the whole music queue ([songIds] in list order, the current title at [index] with [position]) replaces the
     * saved one, when a queue is started and after changes to it (added, moved, removed titles; [SessionQueues] gathers them). The cast
     * player only holds a window of it, so it isn't saved from the player ([saveQueueDebounced]); without this, after the
     * process ended without a rejoin the queue from before casting came back, or one without the changes made while casting.
     * [saveRemotePosition] follows the current song in it. Shuffle and repeat stay the phone's (the cast player knows none); a queue
     * started while casting brings its [shuffle], as starting one on the phone sets it (C3). Must be called on the player thread, like
     * [saveQueueDebounced], which it supersedes.
     */
    fun saveRemoteQueue(songIds: List<Long>, index: Int, position: Long, scope: CoroutineScope, shuffle: Boolean? = null) {
        queueSaveJob?.cancel()
        pendingQueue.set(PendingQueue(songIds, index = null, writes = positionWrites.get()))
        queueSaveJob = scope.launch {
            queueLock.withLock {
                savePendingQueue()
                dataStore.edit {
                    it[KEY_INDEX] = index
                    it[KEY_POSITION] = position
                    if (shuffle != null) it[KEY_SHUFFLE] = shuffle
                }
            }
        }
    }

    /**
     * Queue items for the songs among [mediaIds] (e.g. titles held back from the cast receiver, saved for rejoining after a restart),
     * each with its own media ID, by media ID; songs no longer there and anything else are missing.
     */
    suspend fun songItems(mediaIds: Collection<String>): Map<String, MediaItem> {
        val songIds = mediaIds.associateWith { MediaIds.songId(it) }
        val songs = libraryRepository.songs(songIds.values.filterNotNull().distinct()).associateBy { it.id }
        return buildMap {
            for ((mediaId, songId) in songIds) {
                val item = songs[songId ?: continue]?.toMediaItem() ?: continue
                put(mediaId, if (item.mediaId == mediaId) item else item.buildUpon().setMediaId(mediaId).build())
            }
        }
    }

    /** While casting: the music queue's shuffle changed without a new queue (a mix ended it); the rest of the saved state stays. */
    fun saveShuffle(shuffle: Boolean, scope: CoroutineScope) {
        scope.launch { dataStore.edit { it[KEY_SHUFFLE] = shuffle } }
    }

    /** The music's saved shuffle (e.g. after reattaching to a cast session, when the player doesn't know it). */
    suspend fun savedShuffle(): Boolean = dataStore.data.first()[KEY_SHUFFLE] ?: false

    /** Position and modes of the music queue, even if the player already holds something else (switch to a book). */
    fun saveMusicPosition(index: Int, position: Long, shuffle: Boolean, repeat: Int, scope: CoroutineScope) {
        positionWrites.incrementAndGet()
        scope.launch {
            dataStore.edit {
                it[KEY_INDEX] = index
                it[KEY_POSITION] = position
                it[KEY_SHUFFLE] = shuffle
                it[KEY_REPEAT] = repeat
            }
        }
    }

    /**
     * Remembers whether a book/episode ([bookId]) or music (`null`) played last; exactly that is loaded on start.
     * The book's key ([BookKeys]) is stored so that the file matches on a new device restored from backup.
     */
    fun saveLastBook(bookId: Long?, scope: CoroutineScope) {
        scope.launch {
            val key = bookId?.let { bookKeys.keyOf(it) }.orEmpty()
            dataStore.edit {
                it[KEY_LAST_BOOK] = key
                it.remove(LEGACY_LAST_BOOK)
            }
        }
    }

    /** The book or episode that played last; `null` if music played last or the book doesn't exist here (yet). */
    suspend fun lastBookId(): Long? {
        val prefs = dataStore.data.first()
        val key = prefs[KEY_LAST_BOOK] ?: migrateLegacyLastBook(prefs) ?: return null
        return key.takeIf { it.isNotEmpty() }?.let { bookKeys.idOf(it) }
    }

    /**
     * The book or episode loaded in the player or to be loaded on the next start, on every change; without a
     * connection to the player (which keeps the playback service awake). Earlier `bookId` entries don't count here.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lastBookIds: Flow<Long?> = dataStore.data
        .map { it[KEY_LAST_BOOK].orEmpty() }
        .distinctUntilChanged()
        .mapLatest { key -> key.takeIf { it.isNotEmpty() }?.let { bookKeys.idOf(it) } }

    override suspend fun renameBookKeys(renames: Map<String, String>) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_BOOK]?.let { renames[it] }?.let { prefs[KEY_LAST_BOOK] = it }
        }
    }

    /** Earlier versions stored the `bookId`; it is rewritten into the key once. */
    private suspend fun migrateLegacyLastBook(prefs: Preferences): String? {
        val legacy = prefs[LEGACY_LAST_BOOK] ?: return null
        val key = legacy.takeIf { it != LEGACY_NO_BOOK }?.let { bookKeys.keyOfLegacyId(it) }.orEmpty()
        dataStore.edit {
            it[KEY_LAST_BOOK] = key
            it.remove(LEGACY_LAST_BOOK)
        }
        return key
    }

    /**
     * Songs for the music while the player holds a book or episode: they go into the saved music queue
     * that "Resume music" ([restore]) loads, instead of after the spoken content. With [next] after the saved title, otherwise
     * at the end. Position and modes stay; only an empty queue starts at the first new song. Within [MAX_MUSIC_QUEUE] titles from the
     * saved one on ([insertIntoSavedQueueLimited]); returns what went in.
     */
    suspend fun addToSavedQueue(songIds: List<Long>, next: Boolean): QueueLimitNotice {
        if (songIds.isEmpty()) return QueueLimitNotice(0, 0)
        return queueLock.withLock {
            // The music's queue from just before the switch is still waiting to be saved: it comes first.
            savePendingQueue()
            // Deleted songs stay gaps in it, so the saved index still counts in it; only gaps count as empty.
            val saved = playbackStateRepository.loadQueue().takeUnless { queue -> queue.all { it == PlaybackStateRepository.QUEUE_GAP } }.orEmpty()
            val index = dataStore.data.first()[KEY_INDEX] ?: 0
            val inserted = insertIntoSavedQueueLimited(saved, index, songIds, next)
            playbackStateRepository.saveQueue(inserted.ids)
            if (saved.isEmpty()) {
                dataStore.edit {
                    it[KEY_INDEX] = 0
                    it[KEY_POSITION] = 0L
                }
            }
            inserted.notice
        }
    }

    /**
     * The saved music queue on every change (also when a server is switched off or on), as [restore] loads it; `null` while it is
     * empty. Only observe while spoken content is loaded: with music, the saved title changes with every title change.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val savedQueue: Flow<SavedMusicQueue?> = combine(
        playbackStateRepository.observeQueue(),
        dataStore.data.map { SavedPlace(it[KEY_INDEX] ?: 0, it[KEY_SHUFFLE] ?: false, it[KEY_SHUFFLE_ORDER], it[KEY_SHUFFLE_ORDER_OF]) }
            .distinctUntilChanged(),
        libraryRepository.disabledSources(),
    ) { songIds, place, _ -> songIds to place }.mapLatest { (songIds, place) ->
        val songs = libraryRepository.songs(songIds)
        // As [restore] takes it: only for the very queue it was saved with, and only while every song of it is still there.
        val order = if (place.shuffle && songs.size == songIds.size && place.orderOf == songIds.hashCode()) {
            decodeShuffleOrder(place.order, songIds.size)
        } else {
            null
        }
        savedMusicQueueOf(songs, restoredStart(songIds, songs.mapTo(HashSet()) { it.id }, place.index).index, order)
    }

    private data class SavedPlace(val index: Int, val shuffle: Boolean, val order: String?, val orderOf: Int?)

    suspend fun restore(): RestoredQueue? {
        val songIds = playbackStateRepository.loadQueue()
        val songs = libraryRepository.songs(songIds)
        if (songs.isEmpty()) return null
        val prefs = dataStore.data.first()
        // Songs removed since then are missing from the list: the saved index is counted in the saved one (review H32).
        val start = restoredStart(songIds, songs.mapTo(HashSet()) { it.id }, prefs[KEY_INDEX] ?: 0)
        // A queue saved before the limit (or grown while a book played) comes back with at most MAX_MUSIC_QUEUE titles.
        val queue = limitQueue(songs, start.index, reserve = 0)
        val shuffle = prefs[KEY_SHUFFLE] ?: false
        // The saved shuffle order, only for the very queue it was saved with (nothing removed, added or cut since).
        val order = if (shuffle && songs.size == songIds.size && queue.items.size == songIds.size && prefs[KEY_SHUFFLE_ORDER_OF] == songIds.hashCode()) {
            decodeShuffleOrder(prefs[KEY_SHUFFLE_ORDER], songIds.size)
        } else {
            null
        }
        restoredOrder.set(order?.let { RestoredOrder(songIds, queue.startIndex, it) })
        return RestoredQueue(
            items = queue.items.map { it.toMediaItem() },
            startIndex = queue.startIndex,
            startPositionMs = if (start.sameSong) prefs[KEY_POSITION] ?: 0L else 0L,
            shuffle = shuffle,
            repeatMode = prefs[KEY_REPEAT] ?: Player.REPEAT_MODE_OFF,
        )
    }

    /**
     * The shuffle order the restored queue was saved with, for the player's new queue of [items] starting at [startIndex]: the titles
     * played before the restart stay behind the current one instead of all coming again (shuffle with the endless mix played the mix's
     * titles twice). Only for that queue at its saved title or one that comes after it in that order (a tile of the row "Queue" on
     * Home, which shows that order: the titles in between count as played, as when skipping ahead); resuming at a title that already
     * played shuffles anew. Taken once.
     */
    fun takeRestoredOrder(items: List<MediaItem>, startIndex: Int): IntArray? {
        val restored = restoredOrder.getAndSet(null) ?: return null
        if (items.size != restored.songIds.size) return null
        if (items.indices.any { items[it].songId != restored.songIds[it] }) return null
        if (restored.order.indexOf(startIndex) < restored.order.indexOf(restored.startIndex)) return null
        return restored.order
    }

    private companion object {
        const val QUEUE_SAVE_DELAY_MS = 1_000L
        /** The shuffle order of the saved queue ([encodeShuffleOrder]) and the hash of the song IDs it belongs to. */
        val KEY_SHUFFLE_ORDER = stringPreferencesKey("shuffle_order")
        val KEY_SHUFFLE_ORDER_OF = intPreferencesKey("shuffle_order_of")
        val KEY_INDEX = intPreferencesKey("index")
        val KEY_POSITION = longPreferencesKey("position_ms")
        val KEY_SHUFFLE = booleanPreferencesKey("shuffle")
        val KEY_REPEAT = intPreferencesKey("repeat_mode")
        /** Key of the book ([BookKeys]); empty if music played last. */
        val KEY_LAST_BOOK = stringPreferencesKey("last_book_key")
        val LEGACY_LAST_BOOK = longPreferencesKey("last_book_id")
        const val LEGACY_NO_BOOK = -1L
    }
}
