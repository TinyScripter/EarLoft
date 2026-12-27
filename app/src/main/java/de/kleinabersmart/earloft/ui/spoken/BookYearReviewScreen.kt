package de.kleinabersmart.earloft.ui.spoken

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.AppUris
import de.kleinabersmart.earloft.core.model.BookPersonEntry
import de.kleinabersmart.earloft.core.model.BookYearReview
import de.kleinabersmart.earloft.core.model.FinishedBook
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.LoadState
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.EmptyHint
import de.kleinabersmart.earloft.core.ui.components.GroupMargin
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.LoadFailedHint
import de.kleinabersmart.earloft.core.ui.components.SectionHeader
import de.kleinabersmart.earloft.core.ui.components.TwoColumnMinWidth
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.navigation.BookGroupKind
import de.kleinabersmart.earloft.ui.components.LoadingIndicator
import de.kleinabersmart.earloft.ui.components.keepHorizontalScroll
import de.kleinabersmart.earloft.ui.recap.reviewSpeed
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * The year review of the audiobooks (concept 12.2 "Statistics"): the books finished in the year, author and narrator of the year,
 * discoveries, a few moments and the months. Opened from a year in the books' "Statistics" tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookYearReviewScreen(
    year: Int,
    onBack: () -> Unit,
    onOpenStory: () -> Unit,
    onBookClick: (Long) -> Unit,
    onGroupClick: (BookGroupKind, String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BookYearReviewViewModel = hiltViewModel<BookYearReviewViewModel, BookYearReviewViewModel.Factory>(
        key = "book-review-$year",
    ) { it.create(year) },
) {
    val state by viewModel.review.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.book_review_title, year), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { BackButton(onBack) },
        )
        when (val current = state) {
            LoadState.Loading -> LoadingIndicator()
            LoadState.Failed -> LoadFailedHint()
            LoadState.Missing -> EmptyHint(stringResource(R.string.stats_year_empty, year), Modifier.padding(16.dp))
            is LoadState.Ready -> ReviewList(current.value, onOpenStory, onBookClick, onGroupClick)
        }
    }
}

@Composable
private fun ReviewList(
    review: BookYearReview,
    onOpenStory: () -> Unit,
    onBookClick: (Long) -> Unit,
    onGroupClick: (BookGroupKind, String) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().readableWidth(TwoColumnMinWidth)) {
        item(key = "hero") {
            val finished = review.finishedBooks.size
            ReviewHero(
                year = review.year,
                complete = review.complete,
                totalMs = review.totalMs,
                previousYearMs = review.previousYearMs,
                facts = listOfNotNull(
                    pluralStringResource(R.plurals.book_stats_finished, finished, finished),
                    review.authors.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.book_review_authors, it, it) },
                ),
            ) {
                // Below one second it would say "0 s".
                if (review.silenceSavedMs >= 1_000) {
                    Text(
                        stringResource(R.string.stats_silence_saved, formatListened(review.silenceSavedMs)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
        reviewStoryButton(onOpenStory)
        finishedShelf(review, onBookClick)
        reviewRanking(
            key = "authors",
            title = R.string.book_review_author_of_year,
            entries = review.topAuthors,
            entryKey = { it.name },
            headline = { it.name },
            subtitle = { null },
            detail = { personDetail(it) },
            image = { entry, size -> AuthorArt(entry, size) },
            onClick = { entry -> { onGroupClick(BookGroupKind.AUTHOR, entry.name) } },
        )
        reviewRanking(
            key = "narrators",
            title = R.string.book_review_narrator_of_year,
            entries = review.topNarrators,
            entryKey = { it.name },
            headline = { it.name },
            subtitle = { null },
            detail = { personDetail(it) },
            image = { entry, size -> BookArt(entry.bookId, Modifier.size(size)) },
            onClick = { entry -> { onGroupClick(BookGroupKind.NARRATOR, entry.name) } },
        )
        discoveries(review, onGroupClick)
        reviewSpeed(SpokenMode.BOOKS, review.speed, onBookClick)
        moments(review, onBookClick)
        reviewMonths(review.months)
        item(key = "note") {
            Text(
                stringResource(R.string.book_review_note),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = GroupMargin + 16.dp, vertical = 8.dp),
            )
        }
        item(key = "end") { Box(Modifier.height(16.dp)) }
    }
}

/** Number of finished books and their length together. */
@Composable
internal fun personDetail(entry: BookPersonEntry): String = listOfNotNull(
    pluralStringResource(R.plurals.book_review_books, entry.books, entry.books),
    entry.durationMs.takeIf { it > 0 }?.let { formatListened(it) },
).joinToString(" · ")

/** The author's picture if there is one, otherwise the cover of their most recently finished book. */
@Composable
internal fun AuthorArt(entry: BookPersonEntry, size: Dp) {
    Box(Modifier.size(size)) {
        BookArt(entry.bookId, Modifier.size(size))
        var hasImage by remember(entry.name) { mutableStateOf(true) }
        if (hasImage) {
            AsyncImage(
                model = AppUris.authorImage(entry.name),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { hasImage = false },
                modifier = Modifier.size(size).clip(RoundedCornerShape(8.dp)),
            )
        }
    }
}

/** The books finished in the year as a row of covers with their day, in the order they were finished. */
private fun LazyListScope.finishedShelf(review: BookYearReview, onBookClick: (Long) -> Unit) {
    if (review.finishedBooks.isEmpty()) return
    item(key = "finished-header") { SectionHeader(stringResource(R.string.book_review_finished_title, review.year)) }
    item(key = "finished") {
        val locale = LocalConfiguration.current.locales[0]
        val state = rememberLazyListState()
        LazyRow(
            state = state,
            modifier = Modifier.keepHorizontalScroll(state),
            contentPadding = PaddingValues(horizontal = GroupMargin + 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(review.finishedBooks, key = { it.bookId }) { book ->
                Column(
                    Modifier.width(112.dp).clip(RoundedCornerShape(8.dp)).clickable { onBookClick(book.bookId) },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BookArt(book.bookId, Modifier.fillMaxWidth())
                    Text(book.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        formatDayMonth(book.finishedAt, locale),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Authors whose first finished book falls in the year; left out if nothing was finished before the year. */
private fun LazyListScope.discoveries(review: BookYearReview, onGroupClick: (BookGroupKind, String) -> Unit) {
    if (!review.historyBeforeYear || review.newAuthors == 0) return
    item(key = "discoveries-header") { SectionHeader(stringResource(R.string.review_discoveries)) }
    item(key = "discoveries") {
        StatCard {
            Text(
                pluralStringResource(R.plurals.book_review_new_authors, review.newAuthors, review.newAuthors),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            review.discovery?.let { author ->
                ListItem(
                    overlineContent = { Text(stringResource(R.string.review_discovery)) },
                    headlineContent = { Text(author.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(personDetail(author), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { AuthorArt(author, 56.dp) },
                    modifier = Modifier.clickable { onGroupClick(BookGroupKind.AUTHOR, author.name) },
                )
            }
        }
    }
}

/** First and longest finished book, busiest month and day, longest streak. */
private fun LazyListScope.moments(review: BookYearReview, onBookClick: (Long) -> Unit) {
    val rows = buildList<@Composable () -> Unit> {
        review.finishedBooks.firstOrNull()?.let { book ->
            add {
                BookMoment(R.string.book_review_first_finished, DesignR.drawable.ic_check, book, formatDayMonth(book.finishedAt, LocalConfiguration.current.locales[0]), onBookClick)
            }
        }
        review.longestFinished?.let { book ->
            add { BookMoment(R.string.book_review_longest_finished, DesignR.drawable.ic_history, book, formatListened(book.durationMs), onBookClick) }
        }
        val topMonth = review.topMonth
        val topDay = review.topDay
        if (topMonth != null && topDay != null) addCalendarMoments(topMonth, topDay, review.topDayMs, review.longestStreak)
    }
    reviewMoments(rows)
}

/** A finished book as a moment: title and author, a tap opens the book. */
@Composable
private fun BookMoment(@StringRes label: Int, @DrawableRes icon: Int, book: FinishedBook, detail: String, onBookClick: (Long) -> Unit) {
    ReviewMoment(
        icon = icon,
        label = label,
        value = (listOf(book.title) + book.authors.take(1)).filter { it.isNotBlank() }.joinToString(" · "),
        detail = detail,
        onClick = { onBookClick(book.bookId) },
    )
}
