package de.kleinabersmart.earloft.ui.recap

import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.stats.BookYearReviews
import de.kleinabersmart.earloft.core.data.stats.MusicStatsRepository
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.BookYearReview
import de.kleinabersmart.earloft.core.model.MusicYearReview
import de.kleinabersmart.earloft.core.model.PodcastYearReview
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.ui.components.AlbumArt
import de.kleinabersmart.earloft.ui.components.ArtistAvatar
import de.kleinabersmart.earloft.ui.components.rememberToday
import de.kleinabersmart.earloft.ui.spoken.BookArt
import de.kleinabersmart.earloft.ui.spoken.PodcastArt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/** A picture of the year review: which one depends on the area. */
sealed interface RecapCover {
    data class Album(val albumId: Long) : RecapCover

    /** Without a picture of the artist the cover of [albumId] instead. */
    data class Artist(val artistId: Long, val albumId: Long?) : RecapCover
    data class Podcast(val imageUrl: String?) : RecapCover
    data class Book(val bookId: Long) : RecapCover
}

/** The offer to watch the review of [year] on the Home page of [area]; [watched]: only as one line. */
data class RecapCardState(val area: SpokenMode, val year: Int, val covers: List<RecapCover>, val watched: Boolean)

private const val COLLAGE_COVERS = 3

internal val MusicYearReview.covers: List<RecapCover>
    get() = (topAlbums + topSongs).mapNotNull { it.albumId }.distinct().take(COLLAGE_COVERS).map(RecapCover::Album)
internal val PodcastYearReview.covers: List<RecapCover>
    get() = topPodcasts.mapNotNull { it.imageUrl }.distinct().take(COLLAGE_COVERS).map(RecapCover::Podcast)
internal val BookYearReview.covers: List<RecapCover>
    get() = finishedBooks.takeLast(COLLAGE_COVERS).map { RecapCover.Book(it.bookId) }

/** Whether and how Home offers the year reviews, and what the user decided about them. */
@HiltViewModel
class RecapCardViewModel @Inject constructor(
    private val settings: YearRecapSettings,
    private val music: MusicStatsRepository,
    private val podcasts: StatsRepository,
    private val books: BookYearReviews,
) : ViewModel() {
    val hiddenAreas: Flow<Set<SpokenMode>> = settings.hiddenAreas

    private val loaded = ConcurrentHashMap<Pair<SpokenMode, Int>, List<RecapCover>>()

    /** What [card] gave last, without an entry for `null`. */
    private val shown = ConcurrentHashMap<Pair<SpokenMode, Int>, RecapCardState>()

    /**
     * The card as Home showed it last. Back on Home it has to be there from the first draw: added a moment later, it would shift the
     * restored scroll position by one section, every time.
     */
    fun lastCard(area: SpokenMode, year: Int): RecapCardState? = shown[area to year]

    /** The card of [area] for the review of [year]; `null` if it was hidden or there is too little to look back on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun card(area: SpokenMode, year: Int): Flow<RecapCardState?> =
        settings.isHidden(area, year).flatMapLatest { hidden ->
            if (hidden) {
                flowOf<RecapCardState?>(null)
            } else {
                combine(flow { emit(coversOrNull(area, year)) }, settings.isWatched(area, year)) { covers, watched ->
                    covers?.let { RecapCardState(area, year, it, watched) }
                }
            }
        }.onEach { card -> if (card == null) shown.remove(area to year) else shown[area to year] = card }

    /** The covers of the card, `null` below [MIN_LISTENED_MS] (for books also with a finished one). Only a yes is remembered. */
    private suspend fun coversOrNull(area: SpokenMode, year: Int): List<RecapCover>? {
        loaded[area to year]?.let { return it }
        val covers = try {
            when (area) {
                SpokenMode.MUSIC -> music.yearReview(year)?.takeIf { it.totalMs >= MIN_LISTENED_MS }?.covers
                SpokenMode.PODCASTS -> podcasts.podcastYearReview(year)?.takeIf { it.totalMs >= MIN_LISTENED_MS }?.covers
                SpokenMode.BOOKS -> books.review(year, refresh = false)
                    ?.takeIf { it.totalMs >= MIN_LISTENED_MS || it.finishedBooks.isNotEmpty() }?.covers
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Home works without the card.
            Log.w(TAG, "Year review of $area not available", e)
            null
        }
        return covers?.also { loaded[area to year] = it }
    }

    fun setShown(area: SpokenMode, shown: Boolean) {
        viewModelScope.launch { settings.setShown(area, shown) }
    }

    fun hideOnce(area: SpokenMode, year: Int) {
        viewModelScope.launch { settings.hideOnce(area, year) }
    }

    fun markWatched(area: SpokenMode, year: Int) {
        viewModelScope.launch { settings.markWatched(area, year) }
    }

    private companion object {
        const val TAG = "RecapCard"
        const val MIN_LISTENED_MS = 60 * 60_000L
    }
}

/** The card of [area] for today; `null` outside the days around New Year, once hidden, or with too little to look back on. */
@Composable
fun rememberRecapCard(area: SpokenMode, viewModel: RecapCardViewModel = hiltViewModel()): RecapCardState? {
    val year = recapYear(rememberToday()) ?: return null
    val card by remember(viewModel, area, year) { viewModel.card(area, year) }
        .collectAsStateWithLifecycle(initialValue = viewModel.lastCard(area, year))
    return card
}

/** [card] as the first item of a Home page; nothing without one. */
fun LazyListScope.recapCard(card: RecapCardState?, onOpen: (SpokenMode, Int) -> Unit) {
    if (card == null) return
    item(key = RECAP_KEY) {
        val viewModel: RecapCardViewModel = hiltViewModel()
        val snackbars = LocalSnackbars.current
        val hiddenText = stringResource(R.string.recap_hidden)
        val undoText = stringResource(R.string.action_undo)
        var choosingHide by rememberSaveable { mutableStateOf(false) }
        RecapCard(
            card = card,
            onOpen = { onOpen(card.area, card.year) },
            onHide = { choosingHide = true },
            modifier = Modifier.animateItem(),
        )
        if (choosingHide) {
            HideRecapDialog(
                area = card.area,
                onHide = { forGood ->
                    choosingHide = false
                    if (forGood) viewModel.setShown(card.area, false) else viewModel.hideOnce(card.area, card.year)
                    snackbars.show(hiddenText, actionLabel = undoText, onAction = { viewModel.setShown(card.area, true) })
                },
                onDismiss = { choosingHide = false },
            )
        }
    }
}

/** Hide the review only this time or for good; a tap on one of the two decides and closes. */
@Composable
private fun HideRecapDialog(area: SpokenMode, onHide: (forGood: Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recap_hide_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                HideOption(stringResource(R.string.recap_hide_once), stringResource(R.string.recap_hide_once_summary)) { onHide(false) }
                HideOption(
                    stringResource(R.string.recap_hide_always),
                    stringResource(R.string.recap_hide_always_summary, stringResource(areaTitle(area))),
                ) { onHide(true) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(UiR.string.action_cancel)) } },
    )
}

@Composable
private fun HideOption(title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    )
}

/** Key of the card in the Home lists. */
const val RECAP_KEY = "year-recap"

private val CardShape = RoundedCornerShape(24.dp)

@Composable
internal fun RecapCard(card: RecapCardState, onOpen: () -> Unit, onHide: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val title = stringResource(recapTitle(card.area), card.year)
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clip(CardShape)
            .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.tertiaryContainer)))
            .clickable(onClick = onOpen),
    ) {
        if (card.watched) {
            Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(DesignR.drawable.ic_replay), contentDescription = null, tint = colors.onPrimaryContainer)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onPrimaryContainer)
                    Text(stringResource(R.string.recap_watch_again), style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer)
                }
                IconButton(onClick = onHide) {
                    Icon(
                        painterResource(DesignR.drawable.ic_close),
                        contentDescription = stringResource(R.string.recap_hide),
                        tint = colors.onPrimaryContainer,
                    )
                }
            }
        } else {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (card.covers.isNotEmpty()) RecapCollage(card.covers, 88.dp, Modifier.padding(bottom = 12.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onPrimaryContainer,
                    modifier = Modifier.semantics { heading() },
                )
                Text(stringResource(recapSummary(card.area)), style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
                FlowRow(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = onOpen) {
                        Icon(painterResource(DesignR.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.recap_watch))
                    }
                    TextButton(onClick = onHide) { Text(stringResource(R.string.recap_hide), color = colors.onPrimaryContainer) }
                }
            }
        }
    }
}

/** Up to three covers fanned out, the first one in front. */
@Composable
internal fun RecapCollage(covers: List<RecapCover>, size: Dp, modifier: Modifier = Modifier) {
    val step = size * 0.7f
    Box(modifier.padding(vertical = 4.dp)) {
        covers.take(COLLAGE_COVERS).forEachIndexed { index, cover ->
            RecapArt(
                cover,
                Modifier.offset(x = step * index).zIndex(-index.toFloat()).rotate(if (index % 2 == 0) -4f else 5f).size(size),
                RoundedCornerShape(12.dp),
            )
        }
        // The offset doesn't take up space: the box is as wide as the whole fan.
        Spacer(Modifier.width(size + step * (covers.size.coerceIn(1, COLLAGE_COVERS) - 1)))
    }
}

@Composable
internal fun RecapArt(cover: RecapCover, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(16.dp)) {
    when (cover) {
        is RecapCover.Album -> AlbumArt(cover.albumId, modifier, shape)
        is RecapCover.Artist -> if (cover.albumId == null) {
            ArtistAvatar(cover.artistId, modifier.clip(shape))
        } else {
            Box(modifier) {
                AlbumArt(cover.albumId, Modifier.fillMaxSize(), shape)
                // Draws nothing without a picture.
                AsyncImage(
                    model = AppUris.artistImage(cover.artistId),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize().clip(shape),
                )
            }
        }
        is RecapCover.Podcast -> PodcastArt(cover.imageUrl, modifier, shape)
        is RecapCover.Book -> BookArt(cover.bookId, modifier, shape)
    }
}

/** The switch in the settings of [area] that brings a hidden card back. */
@Composable
fun RecapSwitchRow(area: SpokenMode, viewModel: RecapCardViewModel = hiltViewModel()) {
    val hidden by viewModel.hiddenAreas.collectAsStateWithLifecycle(initialValue = null)
    SwitchRow(
        title = stringResource(R.string.settings_recap),
        summary = stringResource(R.string.settings_recap_summary),
        icon = DesignR.drawable.ic_auto_awesome,
        checked = hidden?.let { area !in it } ?: true,
        onCheckedChange = { viewModel.setShown(area, it) },
    )
}

/** "Your year in music 2026"; takes the year. */
@StringRes
internal fun recapTitle(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.music_review_title
    SpokenMode.PODCASTS -> R.string.podcast_review_title
    SpokenMode.BOOKS -> R.string.book_review_title
}

@StringRes
private fun recapSummary(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.music_review_open_summary
    SpokenMode.PODCASTS -> R.string.podcast_review_open_summary
    SpokenMode.BOOKS -> R.string.book_review_open_summary
}
