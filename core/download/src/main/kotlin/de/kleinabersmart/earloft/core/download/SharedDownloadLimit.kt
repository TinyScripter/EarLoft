package de.kleinabersmart.earloft.core.download

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Automatic downloads that share one small limit (the car, concept 18.8, decision A3): the first [episodes] episodes and [books]
 * books of "Continue listening", then the favorites, newest first, as long as everything fits ([SharedLimitDownloads]). Bound
 * only in the car; there the phone's automations stay off (subscription switch, favorites, servers, albums, book switches).
 *
 * All of it downloads on unmetered networks only (Wi-Fi), whatever the device says about a modem: a car's own modem need not
 * declare the telephony feature (the Automotive emulator has a metered LTE network without it), and would otherwise count as Wi-Fi
 * like a phone's hotspot on a tablet (`hasMobileData`).
 */
data class SharedDownloadLimit(
    val episodes: Int,
    val books: Int,
    /** The limits to choose from, in GB. */
    val choicesGb: List<Int>,
    val defaultGb: Int,
) {
    companion object {
        val CAR = SharedDownloadLimit(episodes = 3, books = 2, choicesGb = listOf(2, 4, 8), defaultGb = 4)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface OptionalSharedDownloadLimitModule {
    @BindsOptionalOf
    fun sharedDownloadLimit(): SharedDownloadLimit
}

/** What the user chose for the [SharedDownloadLimit]: the areas that download and the limit in GB. */
data class SharedLimitChoice(val episodes: Boolean, val books: Boolean, val music: Boolean, val limitGb: Int)

private val Context.sharedLimitDataStore: DataStore<Preferences> by preferencesDataStore(name = "shared_limit_settings")

/**
 * Settings of the [SharedDownloadLimit] (car → Settings → Downloads). Not part of any backup (the car's backup rules exclude
 * the file): they only mean something in the car, and the car keeps its own settings (concept 18.4a).
 */
@Singleton
class SharedLimitSettings @Inject constructor(
    @param:ApplicationContext private val context: Context,
    limit: Optional<SharedDownloadLimit>,
) {
    private val defaultGb = limit.map { it.defaultGb }.orElse(SharedDownloadLimit.CAR.defaultGb)

    /** All areas on by default (decision A3); the limit as the binding says. */
    val choice: Flow<SharedLimitChoice> = context.sharedLimitDataStore.data.map {
        SharedLimitChoice(
            episodes = it[KEY_EPISODES] ?: true,
            books = it[KEY_BOOKS] ?: true,
            music = it[KEY_MUSIC] ?: true,
            limitGb = it[KEY_LIMIT_GB] ?: defaultGb,
        )
    }

    suspend fun setEpisodes(enabled: Boolean) = edit { it[KEY_EPISODES] = enabled }

    suspend fun setBooks(enabled: Boolean) = edit { it[KEY_BOOKS] = enabled }

    suspend fun setMusic(enabled: Boolean) = edit { it[KEY_MUSIC] = enabled }

    suspend fun setLimitGb(gb: Int) = edit { it[KEY_LIMIT_GB] = gb }

    /**
     * Sizes of episodes and books that were downloaded and then had to go because they turned out larger than estimated
     * ([sizesToRemember]), by book ID. Kept across app starts: the car's process starts anew with every drive, and each start
     * would download such a book once more.
     */
    suspend fun knownSizes(): Map<Long, Long> = context.sharedLimitDataStore.data.first().asMap().entries
        .mapNotNull { (key, value) ->
            val id = key.name.removePrefix(SIZE_PREFIX).takeIf { it != key.name }?.toLongOrNull()
            if (id != null && value is Long) id to value else null
        }
        .toMap()

    /** Adds [sizes] to [knownSizes] and drops those of every book not in [keep] (no candidate anymore). */
    suspend fun updateKnownSizes(sizes: Map<Long, Long>, keep: Set<Long>) = edit { prefs ->
        prefs.asMap().keys
            .filter { key -> key.name.startsWith(SIZE_PREFIX) && key.name.removePrefix(SIZE_PREFIX).toLongOrNull() !in keep }
            .forEach { prefs.remove(it) }
        sizes.filterKeys { it in keep }.forEach { (id, bytes) -> prefs[longPreferencesKey(SIZE_PREFIX + id)] = bytes }
    }

    private suspend fun edit(change: (MutablePreferences) -> Unit) {
        context.sharedLimitDataStore.edit(change)
    }

    private companion object {
        val KEY_EPISODES = booleanPreferencesKey("episodes")
        val KEY_BOOKS = booleanPreferencesKey("books")
        val KEY_MUSIC = booleanPreferencesKey("music")
        val KEY_LIMIT_GB = intPreferencesKey("limit_gb")
        const val SIZE_PREFIX = "size_"
    }
}

/** A candidate of the [SharedDownloadLimit] with what its download takes: finished files exactly, the rest estimated. */
internal data class SizedCandidate(val id: Long, val bytes: Long)

/** What the [SharedDownloadLimit] downloads; everything else goes. */
internal data class SharedLimitPlan(val episodes: List<Long>, val books: List<Long>, val songs: List<Long>) {
    val bookIds: Set<Long> get() = (episodes + books).toSet()
}

/**
 * The [SharedDownloadLimit]'s choice, in this order while it fits under [limitBytes]: the episodes and books of "Continue
 * listening" (one that doesn't fit is skipped, a smaller one after it may still come), then the favorites, newest first, up to
 * the first that doesn't fit – the newest ones complete instead of older single songs filling the gaps.
 */
internal fun planSharedLimit(
    episodes: List<SizedCandidate>,
    books: List<SizedCandidate>,
    songs: List<SizedCandidate>,
    limitBytes: Long,
): SharedLimitPlan {
    var left = limitBytes
    val fits = { candidate: SizedCandidate -> (candidate.bytes <= left).also { if (it) left -= candidate.bytes } }
    val chosenEpisodes = episodes.filter(fits).map { it.id }
    val chosenBooks = books.filter(fits).map { it.id }
    val chosenSongs = songs.takeWhile(fits).map { it.id }
    return SharedLimitPlan(chosenEpisodes, chosenBooks, chosenSongs)
}

/**
 * Bytes an episode's or book's download takes: once all its files are finished their size ([doneBytes]), before that an
 * estimate from its duration at [SPOKEN_KBPS] (the server only says the size when the download starts), at least what is finished
 * and what an earlier download of it took ([knownBytes], [sizesToRemember]).
 */
internal fun spokenBytes(durationMs: Long, files: Int, done: Int, doneBytes: Long, knownBytes: Long = 0): Long =
    if (files > 0 && done == files) doneBytes else maxOf(doneBytes, knownBytes, estimatedBytes(durationMs, SPOKEN_KBPS))

/**
 * The sizes to keep of [candidates] the plan leaves out although files of them are downloaded ([downloadedBytes] > 0): they
 * are deleted next, and without their real size the next plan would estimate them small again, download them again and drop
 * them again, without end. Only sizes above what is [known] already.
 */
internal fun sizesToRemember(
    candidates: List<SizedCandidate>,
    planned: Set<Long>,
    downloadedBytes: (Long) -> Long,
    known: Map<Long, Long>,
): Map<Long, Long> = candidates
    .filter { it.id !in planned && downloadedBytes(it.id) > 0 && it.bytes > (known[it.id] ?: 0) }
    .associate { it.id to it.bytes }

/** Bytes a song's download takes: the size the server gave, otherwise from its [bitRate] (bit/s), otherwise at [SONG_FALLBACK_KBPS]. */
internal fun songBytes(durationMs: Long, sizeBytes: Long?, bitRate: Int?): Long = when {
    sizeBytes != null && sizeBytes > 0 -> sizeBytes
    bitRate != null && bitRate > 0 -> durationMs.coerceAtLeast(0) * bitRate / BITS_PER_BYTE / MS_PER_SECOND
    else -> estimatedBytes(durationMs, SONG_FALLBACK_KBPS)
}

/** Audio of [durationMs] at [kbps] kbit/s. */
internal fun estimatedBytes(durationMs: Long, kbps: Int): Long = durationMs.coerceAtLeast(0) * kbps / 8

/** Typical bit rate of podcasts and audiobooks; most are below. */
internal const val SPOKEN_KBPS = 128

/** Songs without size or bit rate: counted generously, like a high-quality MP3. */
internal const val SONG_FALLBACK_KBPS = 320

internal const val BYTES_PER_GB = 1_000_000_000L

private const val BITS_PER_BYTE = 8
private const val MS_PER_SECOND = 1000
