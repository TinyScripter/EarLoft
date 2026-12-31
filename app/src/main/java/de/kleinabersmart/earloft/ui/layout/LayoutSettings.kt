package de.kleinabersmart.earloft.ui.layout

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.kleinabersmart.earloft.core.data.backup.BackedUpSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.layoutSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "layout_settings")

/** Order and visibility of the shelves on Home and the tabs of the library, per area (concept 8 "Customizing Home and Library"). */
@Singleton
class LayoutSettings internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.layoutSettingsDataStore)

    val layouts: Flow<AreaLayouts> = dataStore.data.map { it.layouts() }.distinctUntilChanged()

    /** Stores the order of [list]; [names] are all its entries, hidden ones included. */
    suspend fun setOrder(list: LayoutList<*>, names: List<String>) {
        dataStore.edit { it[orderKey(list)] = names.joinToString(SEPARATOR) }
    }

    /** Shows or hides the entry [name] of [list]; the last visible one stays. */
    suspend fun setShown(list: LayoutList<*>, name: String, shown: Boolean) {
        dataStore.edit { prefs ->
            val hidden = prefs.layouts()[list].hidden.mapTo(HashSet()) { it.name }
            val after = if (shown) hidden - name else hidden + name
            if (list.defaults.any { it.name !in after }) prefs[hiddenKey(list)] = after
        }
    }

    /** Back to the default order with everything shown. */
    suspend fun reset(list: LayoutList<*>) {
        dataStore.edit {
            it.remove(orderKey(list))
            it.remove(hiddenKey(list))
        }
    }

    private companion object {
        const val SEPARATOR = ","

        fun orderKey(list: LayoutList<*>) = stringPreferencesKey("${list.key}_order")
        fun hiddenKey(list: LayoutList<*>) = stringSetPreferencesKey("${list.key}_hidden")

        fun Preferences.layouts() = AreaLayouts(
            LayoutList.all.associate { list ->
                val order = this[orderKey(list)]?.split(SEPARATOR).orEmpty()
                list.key to StoredLayout(order, this[hiddenKey(list)].orEmpty())
            },
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object LayoutSettingsBackupModule {
    /** Part of the full backup (`FullBackup`). */
    @Provides
    @IntoSet
    fun provideBackedUpSettings(@ApplicationContext context: Context) = BackedUpSettings("layout_settings", context.layoutSettingsDataStore)
}
