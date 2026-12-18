package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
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
import coil3.compose.AsyncImage
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.dropUnreadableExtras
import de.kleinabersmart.earloft.ui.components.ArtistAvatar
import de.kleinabersmart.earloft.ui.spoken.BookArt
import de.kleinabersmart.earloft.ui.spoken.PodcastArt
import de.kleinabersmart.earloft.ui.theme.ThemeSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import de.kleinabersmart.earloft.core.ui.R as UiR
import de.kleinabersmart.earloft.core.ui.components.ListItem
import androidx.compose.runtime.getValue

/**
 * Choice of the item of an [ItemWidget] (subscription, artist or author, by the widget's kind) when it is added, via the launcher's
 * "Customize widget", and by a tap on a widget whose item is gone. A tap on an item saves it; back or "Cancel" while adding removes
 * the widget again.
 */
@AndroidEntryPoint
class ItemWidgetConfigActivity : ComponentActivity() {

    @Inject lateinit var themeSettings: ThemeSettings
    @Inject lateinit var podcasts: PodcastRepository
    @Inject lateinit var library: LibraryRepository
    @Inject lateinit var books: BookRepository
    @Inject lateinit var updater: ItemWidgetUpdater

    private val appWidgetId: Int
        get() = intent?.appWidgetIdOrInvalid() ?: AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        // Exported like WidgetConfigActivity: foreign extras must not crash the process (review6 X58).
        intent?.dropUnreadableExtras()
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED, result())
        val kind = ItemWidgetKind.of(this, appWidgetId)
        if (kind == null) {
            finish()
            return
        }
        setTitle(kind.chooseTitle)
        enableEdgeToEdge()
        val choices = choices(kind, resources)
        setContent {
            WidgetConfigTheme(themeSettings) {
                val list by choices.collectAsStateWithLifecycle(initialValue = null)
                val saved by produceState<SavedItem?>(null) { value = SavedItem(savedItemId(kind)) }
                // Until both are read (a few milliseconds): draw nothing rather than briefly an empty list.
                val items = list ?: return@WidgetConfigTheme
                val selected = saved ?: return@WidgetConfigTheme
                ItemWidgetConfigScreen(kind, items, selected.itemId, onSelect = { save(kind, it) }, onCancel = ::finish)
            }
        }
    }

    /** The items to choose from, as the library lists them. */
    private fun choices(kind: ItemWidgetKind, resources: Resources): Flow<List<WidgetChoice>> = when (kind) {
        ItemWidgetKind.PODCAST -> podcasts.feeds.map { feeds ->
            feeds.map { WidgetChoice(it.id, it.title, it.author, ChoiceArt.Podcast(it.imageUrl)) }
        }
        ItemWidgetKind.ARTIST -> library.artists().map { artists ->
            artists.map {
                val albums = it.albumCount
                val count = if (albums > 0) resources.getQuantityString(R.plurals.album_count, albums, albums) else ""
                WidgetChoice(it.id.toString(), it.name, count, ChoiceArt.Artist(it.id))
            }
        }
        ItemWidgetKind.AUTHOR -> books.authors().map { authors ->
            authors.map {
                val count = resources.getQuantityString(R.plurals.book_count, it.books.size, it.books.size)
                WidgetChoice(it.name, it.name, count, ChoiceArt.Author(it.name, it.books.first().book.id))
            }
        }
    }

    private class SavedItem(val itemId: String?)

    /** When customizing, the item chosen before; when adding, `null`. */
    private suspend fun savedItemId(kind: ItemWidgetKind): String? {
        val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        return getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId)[kind.stateKey]
    }

    private fun save(kind: ItemWidgetKind, choice: WidgetChoice) {
        lifecycleScope.launch {
            val context = this@ItemWidgetConfigActivity
            val glanceId = GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(context, glanceId) { it[kind.stateKey] = choice.id }
            kind.widget().update(context, glanceId)
            updater.placementsChanged()
            setResult(RESULT_OK, result())
            finish()
        }
    }

    private fun result(): Intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
}

/** An item in the choice; [id] is what the widget stores. */
private class WidgetChoice(val id: String, val title: String, val subtitle: String, val art: ChoiceArt)

/** The image of a [WidgetChoice], as the library shows it. */
private sealed interface ChoiceArt {
    class Podcast(val imageUrl: String?) : ChoiceArt
    class Artist(val artistId: Long) : ChoiceArt
    class Author(val name: String, val firstBookId: Long) : ChoiceArt
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemWidgetConfigScreen(
    kind: ItemWidgetKind,
    choices: List<WidgetChoice>,
    selectedId: String?,
    onSelect: (WidgetChoice) -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(kind.chooseTitle)) }) },
        // On a surface of its own: a long list (artists, authors) scrolls beneath it.
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onCancel) { Text(stringResource(UiR.string.action_cancel)) }
                }
            }
        },
    ) { padding ->
        if (choices.isEmpty()) {
            Text(
                stringResource(kind.emptyText),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            items(choices, key = { it.id }) { choice ->
                val selected = choice.id == selectedId
                ListItem(
                    headlineContent = { Text(choice.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = choice.subtitle.takeIf { it.isNotBlank() }?.let { subtitle ->
                        { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    },
                    leadingContent = { ChoiceImage(choice.art, Modifier.size(48.dp)) },
                    trailingContent = { RadioButton(selected = selected, onClick = null) },
                    modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) { onSelect(choice) },
                )
            }
        }
    }
}

@Composable
private fun ChoiceImage(art: ChoiceArt, modifier: Modifier) {
    when (art) {
        is ChoiceArt.Podcast -> PodcastArt(art.imageUrl, modifier)
        is ChoiceArt.Artist -> ArtistAvatar(art.artistId, modifier, iconSize = 24.dp)
        // As on the authors' tiles: the image lies over the first book's cover, which stays visible without one.
        is ChoiceArt.Author -> Box(modifier) {
            BookArt(art.firstBookId, Modifier.fillMaxSize())
            AsyncImage(
                model = AppUris.authorImage(art.name),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize().aspectRatio(1f).clip(RoundedCornerShape(8.dp)),
            )
        }
    }
}
