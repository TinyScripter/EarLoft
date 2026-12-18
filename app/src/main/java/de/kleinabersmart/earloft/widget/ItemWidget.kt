package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.MainActivity
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.spoken.AuthorImages
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.data.spoken.BookRepository
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.notification.NewContentTarget.Companion.putNewContentTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The kinds of [ItemWidget], each its own entry in the launcher's widget picker: what is chosen (stored under [stateKey] in the
 * widget's Glance state), the icon without an item and the texts of the choice ([ItemWidgetConfigActivity]).
 */
enum class ItemWidgetKind(
    internal val path: String,
    stateKeyName: String,
    @param:DrawableRes internal val icon: Int,
    @param:StringRes internal val chooseTitle: Int,
    @param:StringRes internal val emptyText: Int,
) {
    PODCAST("podcast", "podcastFeedId", DesignR.drawable.ic_playlist_play, R.string.podcast_widget_config_title, R.string.podcast_widget_config_empty),
    ARTIST("artist", "artistId", DesignR.drawable.ic_person, R.string.artist_widget_config_title, R.string.artist_widget_config_empty),
    AUTHOR("author", "authorName", DesignR.drawable.ic_book, R.string.author_widget_config_title, R.string.author_widget_config_empty),
    ;

    internal val stateKey: Preferences.Key<String> = stringPreferencesKey(stateKeyName)

    internal val receiver: Class<out GlanceAppWidgetReceiver>
        get() = when (this) {
            PODCAST -> PodcastWidgetReceiver::class.java
            ARTIST -> ArtistWidgetReceiver::class.java
            AUTHOR -> AuthorWidgetReceiver::class.java
        }

    internal fun widget(): ItemWidget = when (this) {
        PODCAST -> PodcastWidget()
        ARTIST -> ArtistWidget()
        AUTHOR -> AuthorWidget()
    }

    /** The widgets of this kind on the home screen (also one whose choice is still open). */
    internal fun placedIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, receiver))

    internal companion object {
        /** The kind of widget [appWidgetId]; `null` if it isn't one of the app's [ItemWidget]s (a foreign or stale ID). */
        fun of(context: Context, appWidgetId: Int): ItemWidgetKind? =
            entries.firstOrNull { context.isWidgetOf(appWidgetId, it.receiver) }
    }
}

/** What an [ItemWidget] shows of its item; [imageKey] changes whenever the image would. */
internal data class WidgetItem(val title: String, val subtitle: String, val imageKey: Any?)

/**
 * Widget of a single item of the library, chosen when it is added ([ItemWidgetConfigActivity]): 1 × 1 its image, resizable; with
 * enough room its title beside or below it. A tap opens the item's page ([target]). Without an item (not chosen yet, or gone since)
 * a tap opens the choice again.
 */
abstract class ItemWidget internal constructor(internal val kind: ItemWidgetKind) : GlanceAppWidget() {

    // The image is drawn as large as the widget's actual size allows.
    override val sizeMode: SizeMode = SizeMode.Exact

    /** The item [id] as shown; `null` if it is gone. */
    internal abstract fun item(context: Context, entry: ItemWidgetEntryPoint, id: String): Flow<WidgetItem?>

    internal abstract suspend fun image(entry: ItemWidgetEntryPoint, id: String, item: WidgetItem): Bitmap?

    /** Where a tap leads. */
    internal abstract fun target(id: String): NewContentTarget

    /**
     * The item is read in the composition from the widget's state: while the session still runs, `update` after the choice only
     * recomposes and doesn't call this again. What the state holds at the start is loaded before the first frame, so that the
     * widget doesn't flash the choice first.
     */
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, ItemWidgetEntryPoint::class.java)
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)[kind.stateKey]?.let { itemId ->
            val item = item(context, entry, itemId).first()
            Shown(itemId, item, item?.let { loadImage(entry, itemId, it) })
        }
        provideContent {
            val itemId = currentState<Preferences>()[kind.stateKey]
            val shown by produceState(initial?.takeIf { it.itemId == itemId }, itemId) {
                if (itemId == null) {
                    value = null
                    return@produceState
                }
                item(context, entry, itemId).distinctUntilChanged().collect { item ->
                    val previous = value?.takeIf { it.itemId == itemId && it.item != null && it.item.imageKey == item?.imageKey }
                    value = Shown(itemId, item, if (previous != null) previous.image else item?.let { loadImage(entry, itemId, it) })
                }
            }
            GlanceTheme(colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else appColorProviders()) {
                val item = shown?.item
                when {
                    item != null && itemId != null ->
                        ItemContent(item, shown?.image, kind.icon, openAction(context, kind, target(itemId), appWidgetId))
                    // Chosen just now, still loading: nothing rather than the choice for a moment.
                    itemId != null && shown == null -> Box(GlanceModifier.fillMaxSize()) {}
                    else -> ChooseContent(kind, chooseAction(context, kind, appWidgetId))
                }
            }
        }
    }

    /** What the widget shows for the chosen [itemId]; [item] is `null` if it is gone. */
    private class Shown(val itemId: String, val item: WidgetItem?, val image: Bitmap?)

    /**
     * Downloaded once if it isn't on the device yet; a slow server must not keep the widget from being drawn. At most
     * [IMAGE_SIZE_PX]: stored covers and artist or author photos come larger (up to 1024 px), and with [SizeMode.Exact] one
     * update can carry one bitmap per size, which would exceed the launcher's bitmap memory limit for a widget on smaller screens.
     */
    private suspend fun loadImage(entry: ItemWidgetEntryPoint, id: String, item: WidgetItem): Bitmap? =
        withTimeoutOrNull(IMAGE_TIMEOUT) { image(entry, id, item) }?.scaledDown(IMAGE_SIZE_PX)

    internal companion object {
        const val IMAGE_SIZE_PX = 400
        val IMAGE_TIMEOUT = 10.seconds
    }
}

/** This bitmap with its longest side at most [maxSide] px. */
internal fun Bitmap.scaledDown(maxSide: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= maxSide) return this
    val factor = maxSide.toFloat() / longest
    return scale((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
}

/** Receiver of an [ItemWidget]; reports widgets being placed and removed to the [ItemWidgetUpdater]. */
abstract class ItemWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        placementsChanged(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        placementsChanged(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        placementsChanged(context)
    }

    private fun placementsChanged(context: Context) =
        EntryPointAccessors.fromApplication(context.applicationContext, ItemWidgetEntryPoint::class.java).updater().placementsChanged()
}

private val PADDING = 8.dp

/**
 * Below this width beside the image the title would hardly be readable. A 2 × 1 widget is about 190 × 100 dp on the Pixel 10 Pro,
 * which leaves about 75 dp for the text.
 */
private val TEXT_MIN_WIDTH = 64.dp

/** Height of the title below the image (two lines). */
private val TEXT_BELOW_HEIGHT = 40.dp

/**
 * Only the image while the widget is about square (1 × 1, 2 × 2); in a wide widget the title and subtitle beside it, in a tall one
 * the title below it.
 */
@Composable
private fun ItemContent(item: WidgetItem, image: Bitmap?, @DrawableRes icon: Int, open: Action) {
    val size = LocalSize.current
    when {
        size.width >= size.height + TEXT_MIN_WIDTH -> Row(
            modifier = framed(open),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ItemImage(image, icon, item.title, (size.height - PADDING * 2).coerceAtLeast(0.dp))
            Column(modifier = GlanceModifier.defaultWeight().padding(start = 12.dp)) {
                Title(item.title)
                if (item.subtitle.isNotBlank()) {
                    Text(
                        text = item.subtitle,
                        maxLines = 1,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                        modifier = GlanceModifier.padding(top = 2.dp),
                    )
                }
            }
        }
        size.height >= size.width + TEXT_BELOW_HEIGHT -> Column(
            modifier = framed(open),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ItemImage(image, icon, item.title, (size.width - PADDING * 2).coerceAtLeast(0.dp))
            Box(modifier = GlanceModifier.padding(top = 4.dp)) { Title(item.title, TextAlign.Center) }
        }
        else -> Box(
            modifier = GlanceModifier.fillMaxSize().clickable(open),
            contentAlignment = Alignment.Center,
        ) {
            ItemImage(image, icon, item.title, minOf(size.width, size.height))
        }
    }
}

@Composable
private fun framed(open: Action): GlanceModifier = GlanceModifier
    .fillMaxSize()
    .cornerRadius(16.dp)
    .background(GlanceTheme.colors.widgetBackground)
    .clickable(open)
    .padding(PADDING)

/** The item's image, square; without one the kind's icon on a tinted area. */
@Composable
private fun ItemImage(image: Bitmap?, @DrawableRes icon: Int, title: String, side: Dp) {
    if (image != null) {
        Image(
            provider = ImageProvider(image),
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = GlanceModifier.size(side).cornerRadius(16.dp),
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = GlanceModifier.size(side).cornerRadius(16.dp).background(GlanceTheme.colors.secondaryContainer),
        ) {
            Image(
                provider = ImageProvider(icon),
                contentDescription = title,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                modifier = GlanceModifier.size(side / 2),
            )
        }
    }
}

@Composable
private fun Title(text: String, align: TextAlign = TextAlign.Start) {
    Text(
        text = text,
        maxLines = 2,
        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = align),
    )
}

/** Not configured or the item is gone: the kind's icon; a tap opens the choice. */
@Composable
private fun ChooseContent(kind: ItemWidgetKind, choose: Action) {
    val size = LocalSize.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = GlanceModifier.fillMaxSize().clickable(choose),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = GlanceModifier
                .size(minOf(size.width, size.height))
                .cornerRadius(16.dp)
                .background(GlanceTheme.colors.widgetBackground),
        ) {
            Image(
                provider = ImageProvider(kind.icon),
                contentDescription = LocalContext.current.getString(kind.chooseTitle),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = GlanceModifier.size(minOf(size.width, size.height) / 2),
            )
        }
    }
}

/**
 * The item's page via [MainActivity]. An own address per widget: otherwise the launcher's pending intents of two widgets would be
 * the same and the second one's item would open from both.
 */
private fun openAction(context: Context, kind: ItemWidgetKind, target: NewContentTarget, appWidgetId: Int): Action {
    val intent = Intent(context, MainActivity::class.java)
        .setAction(NewContentTarget.ACTION_OPEN)
        .setData("earloft://widget/${kind.path}/$appWidgetId".toUri())
        .putNewContentTarget(target)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return actionStartActivity(intent)
}

private fun chooseAction(context: Context, kind: ItemWidgetKind, appWidgetId: Int): Action =
    actionStartActivity(
        Intent(context, ItemWidgetConfigActivity::class.java)
            .setData("earloft://widget/${kind.path}-config/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
    )

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ItemWidgetEntryPoint {
    fun podcasts(): PodcastRepository
    fun bookCovers(): BookCovers
    fun library(): LibraryRepository
    fun artwork(): ArtworkRepository
    fun books(): BookRepository
    fun authorImages(): AuthorImages
    fun updater(): ItemWidgetUpdater
}
