package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import de.kleinabersmart.earloft.dropUnreadableExtras
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.theme.ThemeMode
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.settings.areaTitle

/** The widget ID of an intent from the launcher; also of a foreign one whose other extras can't be read. */
internal fun Intent.appWidgetIdOrInvalid(): Int {
    dropUnreadableExtras()
    return getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
}

/**
 * Is [appWidgetId] a widget of [receiver]? The configuration activities are exported (the launcher starts them): a foreign or invalid
 * ID made Glance throw, and the crash took playback in the same process down with it (review D29).
 */
internal fun Context.isWidgetOf(appWidgetId: Int, receiver: Class<*>): Boolean {
    if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return false
    val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider ?: return false
    return provider.packageName == packageName && provider.className == receiver.name
}

/** The theme of the app's own settings (light/dark, system colors); draws nothing until they are read (a few milliseconds). */
@Composable
internal fun WidgetConfigTheme(themeSettings: ThemeSettings, content: @Composable () -> Unit) {
    val themeMode by themeSettings.mode.collectAsStateWithLifecycle(initialValue = null)
    val systemColors by themeSettings.systemColors.collectAsStateWithLifecycle(initialValue = null)
    val darkTheme = when (themeMode ?: return) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    EarLoftTheme(darkTheme = darkTheme, systemColors = systemColors ?: return, content = content)
}

/**
 * Settings of a widget when it is added and later via the launcher's "Customize widget" (note 8.14): sections and
 * colors ([WidgetConfig]). Back or "Cancel" while adding removes the widget again (that is what Android expects).
 */
@AndroidEntryPoint
class WidgetConfigActivity : ComponentActivity() {

    @Inject lateinit var themeSettings: ThemeSettings
    @Inject lateinit var spokenSettings: SpokenSettings

    private val appWidgetId: Int
        get() = intent?.appWidgetIdOrInvalid() ?: AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        // Exported: any app can start this with extras of a class we don't know. Below API 33 reading the widget ID unpacks all of
        // them and throws, and the crash takes the playback service in the same process down (review6 X58, like P39 for MainActivity).
        intent?.dropUnreadableExtras()
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED, result())
        if (!isWidgetOf(appWidgetId, NowPlayingWidgetReceiver::class.java)) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            WidgetConfigTheme(themeSettings) {
                val areas by spokenSettings.areas.collectAsStateWithLifecycle(initialValue = null)
                val saved by produceState<SavedConfig?>(null) { value = SavedConfig(savedConfig()) }
                // Until everything is read (a few milliseconds): draw nothing rather than briefly something wrong.
                val enabledAreas = areas ?: return@WidgetConfigTheme
                val loaded = saved ?: return@WidgetConfigTheme
                WidgetConfigScreen(
                    availableAreas = enabledAreas,
                    initial = loaded.config ?: WidgetConfig(areas = enabledAreas.toSet()),
                    onDone = ::save,
                    onCancel = ::finish,
                )
            }
        }
    }

    private class SavedConfig(val config: WidgetConfig?)

    /** When customizing, the previous settings; when adding, `null`. */
    private suspend fun savedConfig(): WidgetConfig? {
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        return getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId).widgetConfig()
    }

    private fun save(config: WidgetConfig) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { it.setWidgetConfig(config) }
            NowPlayingWidget().update(this@WidgetConfigActivity, glanceId)
            setResult(RESULT_OK, result())
            finish()
        }
    }

    private fun result(): Intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
}

/**
 * Sections (only those enabled in the app; at least one) and colors. Sections that are disabled in the app
 * stay selected as they were when customizing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetConfigScreen(
    availableAreas: List<SpokenMode>,
    initial: WidgetConfig,
    onDone: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
) {
    var areas by rememberSaveable { mutableStateOf(initial.areas.toList()) }
    var colors by rememberSaveable { mutableStateOf(initial.colors) }
    val shownAreas = areas.filter { it in availableAreas }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.widget_config_title)) }) },
        // Above the navigation bar (the activity draws edge to edge, and the Scaffold doesn't inset a bottom bar of its own), on a
        // surface: with a large font the options scroll beneath it.
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(onClick = onCancel) { Text(stringResource(UiR.string.action_cancel)) }
                    Button(
                        onClick = { onDone(WidgetConfig(areas.toSet(), colors)) },
                        enabled = shownAreas.isNotEmpty(),
                    ) { Text(stringResource(R.string.widget_config_done)) }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            SectionTitle(R.string.widget_config_areas)
            Text(
                stringResource(R.string.widget_config_areas_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            availableAreas.forEach { area ->
                val checked = area in areas
                ListItem(
                    headlineContent = { Text(stringResource(areaTitle(area))) },
                    leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
                    modifier = Modifier.toggleable(value = checked, role = Role.Checkbox) { on ->
                        areas = if (on) areas + area else areas - area
                    },
                )
            }
            SectionTitle(R.string.widget_config_colors)
            WidgetColors.entries
                // Material You only exists from Android 12 on.
                .filter { it != WidgetColors.SYSTEM || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
                .forEach { option ->
                    val selected = option == colors
                    ListItem(
                        headlineContent = { Text(stringResource(option.label)) },
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) { colors = option },
                    )
                }
        }
    }
}

@Composable
private fun SectionTitle(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
    )
}

private val WidgetColors.label: Int
    get() = when (this) {
        WidgetColors.COVER -> R.string.widget_colors_cover
        WidgetColors.APP -> R.string.widget_colors_app
        WidgetColors.SYSTEM -> R.string.widget_colors_system
    }
