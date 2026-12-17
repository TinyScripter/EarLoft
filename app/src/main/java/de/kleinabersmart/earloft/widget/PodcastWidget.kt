package de.kleinabersmart.earloft.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.datastore.preferences.core.MutablePreferences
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
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.notification.NewContentTarget.Companion.putNewContentTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.glance.currentState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * Widget of a single podcast subscription, chosen when it is added ([PodcastWidgetConfigActivity]): 1 × 1 its image,
 * resizable; with enough room its title beside or below it. A tap opens the subscription's episodes and syncs it
 * ([NewContentTarget.refreshFeed]). Without a subscription (not chosen yet, or since unsubscribed) a tap opens the choice again.
 */
class PodcastWidget : GlanceAppWidget() {

    // The image is drawn as large as the widget's actual size allows.
    override val sizeMode: SizeMode = SizeMode.Exact

    /**
     * The subscription is read in the composition from the widget's state: while the session still runs, `update` after the choice
     * only recomposes and doesn't call this again. What the state holds at the start is loaded before the first frame, so that
     * the widget doesn't flash the choice first.
     */
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, PodcastWidgetEntryPoint::class.java)
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = getAppWidgetState(context, PreferencesGlanceStateDefinition, id).podcastWidgetFeedId()?.let { feedId ->
            val feed = entry.podcasts().feed(feedId).first().shown()
            Shown(feedId, feed, feed?.let { entry.image(it) })
        }
        provideContent {
            val feedId = currentState<Preferences>().podcastWidgetFeedId()
            val shown by produceState(initial?.takeIf { it.feedId == feedId }, feedId) {
                if (feedId == null) {
                    value = null
                    return@produceState
                }
                entry.podcasts().feed(feedId)
                    .map { it.shown() }
                    .distinctUntilChanged { old, new -> old?.title == new?.title && old?.author == new?.author && old?.imageUrl == new?.imageUrl }
                    .collect { feed ->
                        val previous = value?.takeIf { it.feedId == feedId && it.feed?.imageUrl == feed?.imageUrl }
                        value = Shown(feedId, feed, if (previous != null) previous.image else feed?.let { entry.image(it) })
                    }
            }
            GlanceTheme(colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else appColorProviders()) {
                val feed = shown?.feed
                when {
                    feed != null -> PodcastContent(feed, shown?.image, openAction(context, feed.id, appWidgetId))
                    // Chosen just now, still loading: nothing rather than the choice for a moment.
                    feedId != null && shown == null -> Box(GlanceModifier.fillMaxSize()) {}
                    else -> ChooseContent(chooseAction(context, appWidgetId))
                }
            }
        }
    }

    /** What the widget shows for the chosen subscription [feedId]; [feed] is `null` if it is gone. */
    private class Shown(val feedId: String, val feed: PodcastFeed?, val image: Bitmap?)

    /** As in the choice: neither trial subscriptions (one remains after unsubscribing) nor archived ones, which are listed nowhere. */
    private fun PodcastFeed?.shown(): PodcastFeed? = this?.takeIf { it.subscribed && !it.archived }

    /** Downloaded once if it isn't on the device yet; a slow server must not keep the widget from being drawn. */
    private suspend fun PodcastWidgetEntryPoint.image(feed: PodcastFeed): Bitmap? =
        withTimeoutOrNull(IMAGE_TIMEOUT) { bookCovers().feedThumbnail(feed.id, IMAGE_SIZE_PX) }

    private companion object {
        const val IMAGE_SIZE_PX = 400
        val IMAGE_TIMEOUT = 10.seconds
    }
}

class PodcastWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PodcastWidget()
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
 * Only the image while the widget is about square (1 × 1, 2 × 2); in a wide widget the title and author beside it, in a tall one
 * the title below it.
 */
@Composable
private fun PodcastContent(feed: PodcastFeed, image: Bitmap?, open: Action) {
    val size = LocalSize.current
    when {
        size.width >= size.height + TEXT_MIN_WIDTH -> Row(
            modifier = framed(open),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PodcastImage(image, feed.title, (size.height - PADDING * 2).coerceAtLeast(0.dp))
            Column(modifier = GlanceModifier.defaultWeight().padding(start = 12.dp)) {
                Title(feed.title)
                if (feed.author.isNotBlank()) {
                    Text(
                        text = feed.author,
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
            PodcastImage(image, feed.title, (size.width - PADDING * 2).coerceAtLeast(0.dp))
            Box(modifier = GlanceModifier.padding(top = 4.dp)) { Title(feed.title, TextAlign.Center) }
        }
        else -> Box(
            modifier = GlanceModifier.fillMaxSize().clickable(open),
            contentAlignment = Alignment.Center,
        ) {
            PodcastImage(image, feed.title, minOf(size.width, size.height))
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

/** The subscription's image, square; without one the podcast icon on a tinted area. */
@Composable
private fun PodcastImage(image: Bitmap?, title: String, side: Dp) {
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
                provider = ImageProvider(DesignR.drawable.ic_playlist_play),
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

/** Not configured or the subscription is gone: the podcast icon; a tap opens the choice. */
@Composable
private fun ChooseContent(choose: Action) {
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
                provider = ImageProvider(DesignR.drawable.ic_playlist_play),
                contentDescription = LocalContext.current.getString(R.string.podcast_widget_choose),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = GlanceModifier.size(minOf(size.width, size.height) / 2),
            )
        }
    }
}

/**
 * The subscription's page in Podcasts; [MainActivity] syncs it too. An own address per widget: otherwise the launcher's pending
 * intents of two widgets would be the same and the second one's subscription would open from both.
 */
private fun openAction(context: Context, feedId: String, appWidgetId: Int): Action {
    val intent = Intent(context, MainActivity::class.java)
        .setAction(NewContentTarget.ACTION_OPEN)
        .setData("earloft://widget/podcast/$appWidgetId".toUri())
        .putNewContentTarget(NewContentTarget(SpokenMode.PODCASTS, feedId = feedId, refreshFeed = true))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return actionStartActivity(intent)
}

private fun chooseAction(context: Context, appWidgetId: Int): Action =
    actionStartActivity(
        Intent(context, PodcastWidgetConfigActivity::class.java)
            .setData("earloft://widget/podcast-config/$appWidgetId".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
    )

private val KEY_FEED_ID = stringPreferencesKey("podcastFeedId")

/** The chosen subscription from the widget's state (Glance, per widget); `null` as long as none was chosen. */
fun Preferences.podcastWidgetFeedId(): String? = this[KEY_FEED_ID]

fun MutablePreferences.setPodcastWidgetFeedId(feedId: String) {
    this[KEY_FEED_ID] = feedId
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface PodcastWidgetEntryPoint {
    fun podcasts(): PodcastRepository
    fun bookCovers(): BookCovers
}
