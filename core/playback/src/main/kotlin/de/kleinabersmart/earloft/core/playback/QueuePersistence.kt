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
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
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
internal fun insertIntoSavedQueue(saved: List<Long>, savedIndex: Int, songIds: List<Long>, next: Boolean): List<Long> {
    if (saved.isEmpty()) return songIds
    val base = if (savedIndex > saved.lastIndex) saved + List(savedIndex - saved.lastIndex) { PlaybackStateRepository.QUEUE_GAP } else saved
    if (!next) return base + songIds
    val at = savedIndex.coerceIn(0, base.lastIndex) + 1
    return base.take(at) + songIds + base.drop(at)
}

/**
 * The saved queue from [songs] with the title at [savedIndex], limited like [QueuePersistence.restore] (index and at most
 * [MAX_MUSIC_QUEUE] titles); `null` if empty.
 */
internal fun savedMusicQueueOf(songs: List<Song>, savedIndex: Int): SavedMusicQueue? {
    if (songs.isEmpty()) return null
    val queue = limitQueue(songs, savedIndex.coerceIn(0, songs.lastIndex))
    val entries = queue.items.map { QueueEntry(songId = it.id, title = it.title, artist = it.artist, albumId = it.albumId, albumTitle = it.albumTitle) }
    return SavedMusicQueue(entries, queue.startIndex)
}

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
    private val pendingQueue = AtomicReference<List<Long>?>(null)

    /** Read-modify-write of the saved queue ([addToSavedQueue]) and the delayed save must not interleave. */
    private val queueLock = Mutex()

    /** Must be called on the player thread; reads the state there and saves asynchronously. */
    fun saveQueueDebounced(player: Player, scope: CoroutineScope) {
        val songIds = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).songId }
        pendingQueue.set(songIds)
        queueSaveJob?.cancel()
        queueSaveJob = scope.launch {
            delay(QUEUE_SAVE_DELAY_MS)
            queueLock.withLock { savePendingQueue() }
        }
    }

    /** Under [queueLock]. */
    private suspend fun savePendingQueue() {
        pendingQueue.getAndSet(null)?.let { playbackStateRepository.saveQueue(it) }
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
     * [saveRemotePosition] follows the current song in it. Shuffle and repeat stay the phone's (the cast player knows none).
     * Must be called on the player thread, like [saveQueueDebounced], which it supersedes.
     */
    fun saveRemoteQueue(songIds: List<Long>, index: Int, position: Long, scope: CoroutineScope) {
        queueSaveJob?.cancel()
        pendingQueue.set(songIds)
        queueSaveJob = scope.launch {
            queueLock.withLock {
                savePendingQueue()
                dataStore.edit {
                    it[KEY_INDEX] = index
                    it[KEY_POSITION] = position
                }
            }
        }
    }

    /** The music's saved shuffle (e.g. after reattaching to a cast session, when the player doesn't know it). */
    suspend fun savedShuffle(): Boolean = dataStore.data.first()[KEY_SHUFFLE] ?: false

    /** Position and modes of the music queue, even if the player already holds something else (switch to a book). */
    fun saveMusicPosition(index: Int, position: Long, shuffle: Boolean, repeat: Int, scope: CoroutineScope) {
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
     * at the end. Position and modes stay; only an empty queue starts at the first new song.
     */
    suspend fun addToSavedQueue(songIds: List<Long>, next: Boolean) {
        if (songIds.isEmpty()) return
        queueLock.withLock {
            // The music's queue from just before the switch is still waiting to be saved: it comes first.
            savePendingQueue()
            // Deleted songs stay gaps in it, so the saved index still counts in it; only gaps count as empty.
            val saved = playbackStateRepository.loadQueue().takeUnless { queue -> queue.all { it == PlaybackStateRepository.QUEUE_GAP } }.orEmpty()
            val index = dataStore.data.first()[KEY_INDEX] ?: 0
            playbackStateRepository.saveQueue(insertIntoSavedQueue(saved, index, songIds, next))
            if (saved.isEmpty()) {
                dataStore.edit {
                    it[KEY_INDEX] = 0
                    it[KEY_POSITION] = 0L
                }
            }
        }
    }

    /**
     * The saved music queue on every change, as [restore] loads it; `null` while it is empty. Only
     * observe while spoken content is loaded: with music, the saved title changes with every title change.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val savedQueue: Flow<SavedMusicQueue?> = combine(
        playbackStateRepository.observeQueue(),
        dataStore.data.map { it[KEY_INDEX] ?: 0 }.distinctUntilChanged(),
        ::Pair,
    ).mapLatest { (songIds, index) ->
        val songs = libraryRepository.songs(songIds)
        savedMusicQueueOf(songs, restoredStart(songIds, songs.mapTo(HashSet()) { it.id }, index).index)
    }

    suspend fun restore(): RestoredQueue? {
        val songIds = playbackStateRepository.loadQueue()
        val songs = libraryRepository.songs(songIds)
        if (songs.isEmpty()) return null
        val prefs = dataStore.data.first()
        // Songs removed since then are missing from the list: the saved index is counted in the saved one (review H32).
        val start = restoredStart(songIds, songs.mapTo(HashSet()) { it.id }, prefs[KEY_INDEX] ?: 0)
        // A queue saved before the limit (or grown while a book played) comes back with at most MAX_MUSIC_QUEUE titles.
        val queue = limitQueue(songs, start.index)
        return RestoredQueue(
            items = queue.items.map { it.toMediaItem() },
            startIndex = queue.startIndex,
            startPositionMs = if (start.sameSong) prefs[KEY_POSITION] ?: 0L else 0L,
            shuffle = prefs[KEY_SHUFFLE] ?: false,
            repeatMode = prefs[KEY_REPEAT] ?: Player.REPEAT_MODE_OFF,
        )
    }

    private companion object {
        const val QUEUE_SAVE_DELAY_MS = 1_000L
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
