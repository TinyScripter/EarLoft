package de.kleinabersmart.earloft.core.playback.waveform

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.playback.playbackSettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Look of the seek bar in the music player. */
enum class SeekBarStyle {
    /** Rounded bars with a faint reflection below. */
    BARS,

    /** Fine outline, mirrored at the middle. */
    WAVEFORM,

    /** The plain slider. */
    PLAIN,
}

@Singleton
class SeekBarSettings @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    val style: Flow<SeekBarStyle> = context.playbackSettingsDataStore.data.map { prefs ->
        SeekBarStyle.entries.firstOrNull { it.name == prefs[KEY_STYLE] } ?: DEFAULT
    }

    suspend fun setStyle(style: SeekBarStyle) {
        context.playbackSettingsDataStore.edit { it[KEY_STYLE] = style.name }
    }

    companion object {
        val DEFAULT = SeekBarStyle.BARS
        private val KEY_STYLE = stringPreferencesKey("seek_bar_style")
    }
}
