package de.kleinabersmart.earloft.core.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.lyricsSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "lyrics_settings")

/**
 * Lyrics settings: lyrics from the internet (off by default because title and artist are sent to third parties, LRCLIB) and the
 * current line in the mini player (off by default).
 */
@Singleton
class LyricsSettings @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /** Look up missing or plain-only lyrics on LRCLIB. */
    val onlineLyrics: Flow<Boolean> = context.lyricsSettingsDataStore.data.map { it[KEY_ONLINE_LYRICS] ?: false }

    internal suspend fun setOnlineLyrics(enabled: Boolean) {
        context.lyricsSettingsDataStore.edit { it[KEY_ONLINE_LYRICS] = enabled }
    }

    /** The mini player shows the current line of synced lyrics instead of the artist. */
    val miniPlayerLyrics: Flow<Boolean> = context.lyricsSettingsDataStore.data.map { it[KEY_MINI_PLAYER_LYRICS] ?: false }

    suspend fun setMiniPlayerLyrics(enabled: Boolean) {
        context.lyricsSettingsDataStore.edit { it[KEY_MINI_PLAYER_LYRICS] = enabled }
    }

    private companion object {
        val KEY_ONLINE_LYRICS = booleanPreferencesKey("online_lyrics")
        val KEY_MINI_PLAYER_LYRICS = booleanPreferencesKey("mini_player_lyrics")
    }
}
