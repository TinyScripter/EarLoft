package de.kleinabersmart.earloft.cast

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.days

/**
 * Receiver models that broke off an Ogg file on this phone's sessions ([OggBreakOffWatch]), so the next session with one of them gets
 * Ogg transcoded from the first title on. By model, as all receivers of one run the same software. Each entry holds for [KEEP_MS];
 * then Ogg is tried again, since an update of the receiver may have fixed it. Not part of the backup.
 */
@Singleton
class OggBreakOffModels @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun remember(modelName: String?, nowMs: Long = System.currentTimeMillis()) {
        prefs.edit { putLong(key(modelName) ?: return, nowMs) }
    }

    /** Whether [modelName] was remembered within the last [KEEP_MS]; an entry from the future (the clock was wrong) doesn't count. */
    fun contains(modelName: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = key(modelName) ?: return false
        if (!prefs.contains(key)) return false
        if (nowMs - prefs.getLong(key, 0) in 0 until KEEP_MS) return true
        prefs.edit { remove(key) }
        return false
    }

    private fun key(modelName: String?): String? = modelName?.trim()?.lowercase()?.ifEmpty { null }

    internal companion object {
        /** Also in `backup_rules.xml` and `data_extraction_rules.xml`. */
        private const val PREFS = "cast_ogg_models"
        val KEEP_MS = 90.days.inWholeMilliseconds
    }
}
