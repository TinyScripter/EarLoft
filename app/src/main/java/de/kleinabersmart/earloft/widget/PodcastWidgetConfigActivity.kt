package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.dropUnreadableExtras
import de.kleinabersmart.earloft.ui.components.ListItem
import de.kleinabersmart.earloft.ui.spoken.PodcastArt
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Choice of the subscription for a [PodcastWidget] when it is added, via the launcher's "Customize widget", and by a tap on a
 * widget whose subscription is gone. A tap on a subscription saves it; back or "Cancel" while adding removes the widget again.
 */
@AndroidEntryPoint
class PodcastWidgetConfigActivity : ComponentActivity() {

    @Inject lateinit var themeSettings: ThemeSettings
    @Inject lateinit var podcasts: PodcastRepository

    private val appWidgetId: Int
        get() = intent?.appWidgetIdOrInvalid() ?: AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        // Exported like WidgetConfigActivity: foreign extras must not crash the process (review6 X58).
        intent?.dropUnreadableExtras()
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED, result())
        if (!isWidgetOf(appWidgetId, PodcastWidgetReceiver::class.java)) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            WidgetConfigTheme(themeSettings) {
                val feeds by podcasts.feeds.collectAsStateWithLifecycle(initialValue = null)
                val saved by produceState<SavedFeed?>(null) { value = SavedFeed(savedFeedId()) }
                // Until both are read (a few milliseconds): draw nothing rather than briefly an empty list.
                val list = feeds ?: return@WidgetConfigTheme
                val selected = saved ?: return@WidgetConfigTheme
                PodcastWidgetConfigScreen(list, selected.feedId, onSelect = ::save, onCancel = ::finish)
            }
        }
    }

    private class SavedFeed(val feedId: String?)

    /** When customizing, the subscription chosen before; when adding, `null`. */
    private suspend fun savedFeedId(): String? {
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        return getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId).podcastWidgetFeedId()
    }

    private fun save(feed: PodcastFeed) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@PodcastWidgetConfigActivity).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this@PodcastWidgetConfigActivity, glanceId) { it.setPodcastWidgetFeedId(feed.id) }
            PodcastWidget().update(this@PodcastWidgetConfigActivity, glanceId)
            setResult(RESULT_OK, result())
            finish()
        }
    }

    private fun result(): Intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PodcastWidgetConfigScreen(
    feeds: List<PodcastFeed>,
    selectedId: String?,
    onSelect: (PodcastFeed) -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.podcast_widget_config_title)) }) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    ) { padding ->
        if (feeds.isEmpty()) {
            Text(
                stringResource(R.string.podcast_widget_config_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            items(feeds, key = { it.id }) { feed ->
                val selected = feed.id == selectedId
                ListItem(
                    headlineContent = { Text(feed.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = feed.author.takeIf { it.isNotBlank() }?.let { author ->
                        { Text(author, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    },
                    leadingContent = { PodcastArt(feed.imageUrl, Modifier.size(48.dp)) },
                    trailingContent = { RadioButton(selected = selected, onClick = null) },
                    modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) { onSelect(feed) },
                )
            }
        }
    }
}
