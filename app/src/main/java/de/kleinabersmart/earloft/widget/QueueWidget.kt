package de.kleinabersmart.earloft.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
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
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.notification.NewContentTarget
import de.kleinabersmart.earloft.notification.NewContentTarget.Companion.putNewContentTarget
import de.kleinabersmart.earloft.ui.spoken.formatDuration
import kotlinx.coroutines.flow.first
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The podcast queue as a scrollable list (podcast_improvements 6.4): image, title, podcast and time left of each episode. A tap on
 * an episode plays it without opening the app (the one playing right now pauses); the heading opens the queue in the app.
 */
class QueueWidget : GlanceAppWidget() {

    // A list scrolls anyway; one layout keeps the images in the update once instead of once per size.
    override val sizeMode: SizeMode = SizeMode.Single

    /** The queue is loaded before the first frame, so the widget doesn't flash "empty" first. */
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val updater = EntryPointAccessors.fromApplication(context.applicationContext, QueueWidgetEntryPoint::class.java).queueWidgetUpdater()
        val initial = updater.content.first()
        provideContent {
            val content by produceState(initial) { updater.content.collect { value = it } }
            GlanceTheme(colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else appColorProviders()) {
                QueueContent(content)
            }
        }
    }
}

/** Receiver of the [QueueWidget]; reports widgets being placed and removed to the [QueueWidgetUpdater]. */
class QueueWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QueueWidget()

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
        EntryPointAccessors.fromApplication(context.applicationContext, QueueWidgetEntryPoint::class.java)
            .queueWidgetUpdater()
            .placementsChanged()
}

private val IMAGE_SIZE = 44.dp

@Composable
private fun QueueContent(content: QueueWidgetContent) {
    val context = LocalContext.current
    val open = openQueueAction(context)
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(16.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(bottom = 4.dp).clickable(open),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = context.getString(R.string.player_queue),
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                modifier = GlanceModifier.defaultWeight(),
            )
            if (content.total > 0) {
                Text(
                    text = context.resources.getQuantityString(R.plurals.count_episodes, content.total, content.total),
                    maxLines = 1,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                )
            }
        }
        if (content.rows.isEmpty()) {
            Box(
                modifier = GlanceModifier.fillMaxSize().clickable(open),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = context.getString(R.string.podcast_queue_empty),
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp, textAlign = TextAlign.Center),
                )
            }
        } else {
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                items(content.rows, itemId = { it.bookId }) { row ->
                    QueueRow(row, content.images[row.bookId])
                }
            }
        }
    }
}

@Composable
private fun QueueRow(row: QueueWidgetRow, image: Bitmap?) {
    val context = LocalContext.current
    val action = if (row.playing) {
        actionSendBroadcast(WidgetCommandReceiver.intent(context, WidgetCommandReceiver.PAUSE))
    } else {
        actionSendBroadcast(WidgetCommandReceiver.intent(context, WidgetCommandReceiver.RESUME_BOOK, row.bookId))
    }
    val time = row.remainingMs?.let { remaining ->
        val duration = formatDuration(context.resources, remaining)
        if (row.started) context.getString(R.string.book_remaining, duration) else duration
    }
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).clickable(action),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeImage(image)
        Column(modifier = GlanceModifier.defaultWeight().padding(start = 10.dp, end = 8.dp)) {
            Text(
                text = row.title,
                maxLines = 2,
                style = TextStyle(
                    color = if (row.playing) GlanceTheme.colors.primary else GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Text(
                text = listOfNotNull(row.podcast.ifBlank { null }, time).joinToString(" · "),
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
            )
        }
        Image(
            provider = ImageProvider(if (row.playing) DesignR.drawable.ic_pause else DesignR.drawable.ic_play),
            contentDescription = context.getString(if (row.playing) R.string.action_pause else R.string.action_play),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
            modifier = GlanceModifier.size(24.dp),
        )
    }
}

/** The episode's image (its own or the podcast's); without one the podcast icon on a tinted area. */
@Composable
private fun EpisodeImage(image: Bitmap?) {
    if (image != null) {
        Image(
            provider = ImageProvider(image),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = GlanceModifier.size(IMAGE_SIZE).cornerRadius(8.dp),
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = GlanceModifier.size(IMAGE_SIZE).cornerRadius(8.dp).background(GlanceTheme.colors.secondaryContainer),
        ) {
            Image(
                provider = ImageProvider(DesignR.drawable.ic_playlist_play),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                modifier = GlanceModifier.size(IMAGE_SIZE / 2),
            )
        }
    }
}

/** The podcast queue in the app. */
private fun openQueueAction(context: Context): Action =
    actionStartActivity(
        Intent(context, MainActivity::class.java)
            .setAction(NewContentTarget.ACTION_OPEN)
            .setData("earloft://widget/queue".toUri())
            .putNewContentTarget(NewContentTarget(SpokenMode.PODCASTS, podcastQueue = true))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface QueueWidgetEntryPoint {
    fun queueWidgetUpdater(): QueueWidgetUpdater
}
