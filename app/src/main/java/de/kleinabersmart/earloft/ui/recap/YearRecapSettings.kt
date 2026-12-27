package de.kleinabersmart.earloft.ui.recap

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.kleinabersmart.earloft.core.data.backup.BackedUpSettings
import de.kleinabersmart.earloft.core.model.SpokenMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.Month
import javax.inject.Inject
import javax.inject.Singleton

private val Context.yearRecapDataStore: DataStore<Preferences> by preferencesDataStore(name = "year_recap")

private const val FIRST_DAY_IN_DECEMBER = 25
private const val LAST_DAY_IN_JANUARY = 6

/**
 * The year whose review Home offers on [date]: from December 25 (the last seven days of the year) to January 6, then the year
 * that has just ended; `null` on all other days.
 */
fun recapYear(date: LocalDate): Int? = when {
    date.month == Month.DECEMBER && date.dayOfMonth >= FIRST_DAY_IN_DECEMBER -> date.year
    date.month == Month.JANUARY && date.dayOfMonth <= LAST_DAY_IN_JANUARY -> date.year - 1
    else -> null
}

/** What the user decided about the year review on Home (concept 8 "Year review as a story"), per area. */
@Singleton
class YearRecapSettings internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.yearRecapDataStore)

    /** Areas whose review never appears on Home; it stays reachable from the statistics. */
    val hiddenAreas: Flow<Set<SpokenMode>> = dataStore.data
        .map { prefs -> SpokenMode.entries.filterTo(HashSet()) { it.name in prefs[KEY_HIDDEN].orEmpty() } as Set<SpokenMode> }
        .distinctUntilChanged()

    /** Shows the review of [area] on Home every year or never; showing it also takes back a [hideOnce]. */
    suspend fun setShown(area: SpokenMode, shown: Boolean) {
        dataStore.edit { prefs ->
            val hidden = prefs[KEY_HIDDEN].orEmpty()
            prefs[KEY_HIDDEN] = if (shown) hidden - area.name else hidden + area.name
            if (shown) prefs[KEY_HIDDEN_ONCE] = prefs[KEY_HIDDEN_ONCE].orEmpty().filterTo(HashSet()) { !it.startsWith("${area.name}-") }
        }
    }

    /** Hides only the review of [year]; the next one appears again. */
    suspend fun hideOnce(area: SpokenMode, year: Int) {
        dataStore.edit { it.addForYear(KEY_HIDDEN_ONCE, area, year) }
    }

    /** Whether Home leaves out the review of [year], for this time or for good. */
    fun isHidden(area: SpokenMode, year: Int): Flow<Boolean> = dataStore.data
        .map { area.name in it[KEY_HIDDEN].orEmpty() || yearKey(area, year) in it[KEY_HIDDEN_ONCE].orEmpty() }
        .distinctUntilChanged()

    /** Whether the review of [year] has been watched; Home then only offers it in one line. */
    fun isWatched(area: SpokenMode, year: Int): Flow<Boolean> =
        dataStore.data.map { yearKey(area, year) in it[KEY_WATCHED].orEmpty() }.distinctUntilChanged()

    suspend fun markWatched(area: SpokenMode, year: Int) {
        dataStore.edit { it.addForYear(KEY_WATCHED, area, year) }
    }

    /** Only the current year matters; older entries go. */
    private fun MutablePreferences.addForYear(key: Preferences.Key<Set<String>>, area: SpokenMode, year: Int) {
        this[key] = this[key].orEmpty().filterTo(HashSet()) { it.endsWith("-$year") } + yearKey(area, year)
    }

    private companion object {
        val KEY_HIDDEN = stringSetPreferencesKey("hidden_areas")
        val KEY_HIDDEN_ONCE = stringSetPreferencesKey("hidden_once")
        val KEY_WATCHED = stringSetPreferencesKey("watched")

        fun yearKey(area: SpokenMode, year: Int) = "${area.name}-$year"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object YearRecapSettingsBackupModule {
    /** Part of the full backup (`FullBackup`). */
    @Provides
    @IntoSet
    fun provideBackedUpSettings(@ApplicationContext context: Context) = BackedUpSettings("year_recap", context.yearRecapDataStore)
}
