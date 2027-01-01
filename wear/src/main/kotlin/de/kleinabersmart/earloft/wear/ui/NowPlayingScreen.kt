package de.kleinabersmart.earloft.wear.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.PagerDefaults
import androidx.wear.compose.foundation.pager.PagerState
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.PagerScaffoldDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import de.kleinabersmart.earloft.core.model.BookChapter
import de.kleinabersmart.earloft.core.model.SpokenPosition
import de.kleinabersmart.earloft.core.playback.MixStart
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import de.kleinabersmart.earloft.wear.R
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Now playing (Wear concept 11): the cover, slightly blurred, fills the circle inside the progress ring; on top of it title and
 * controls, play/pause exactly in the center. Accent colors come from the cover, the crown changes the volume.
 * Without a suitable output (headphones) playback pauses; a tap on the hint opens the Bluetooth settings.
 * For a book or episode the buttons next to play/pause skip by the skip intervals, and there is no shuffle then;
 * with chapters the current one is shown above the title, and a button next to the sleep timer opens the list; another one sets
 * a bookmark, which goes to the phone. For books with
 * chapters the ring only shows the current chapter ([RingWindow]).
 */
@Composable
fun NowPlayingScreen(
    onOpenSleepTimer: () -> Unit = {},
    onOpenChapters: () -> Unit = {},
    viewModel: PlayerViewModel = hiltViewModel(),
) {
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val chapter by viewModel.currentChapter.collectAsStateWithLifecycle()
    NowPlayingHost(
        viewModel,
        onOpenSleepTimer = onOpenSleepTimer,
        chapter = chapter,
        chaptersAvailable = chapters.isNotEmpty(),
        onOpenChapters = onOpenChapters,
    )
}

/**
 * The phone's now playing view (Wear concept 15): the same view, but controls and display belong to the phone.
 * The crown changes the phone's volume; sleep timer (the phone's, only if it offers one) and chapters as on the watch
 * itself.
 */
@Composable
fun RemoteNowPlayingScreen(
    onOpenSleepTimer: () -> Unit = {},
    onOpenChapters: () -> Unit = {},
    viewModel: RemotePlayerViewModel = hiltViewModel(),
) {
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val chapter by viewModel.currentChapter.collectAsStateWithLifecycle()
    val sleepTimerSupported by viewModel.sleepTimerSupported.collectAsStateWithLifecycle()
    NowPlayingHost(
        viewModel,
        onOpenSleepTimer = onOpenSleepTimer,
        sleepTimerAvailable = sleepTimerSupported,
        chapter = chapter,
        chaptersAvailable = chapters.isNotEmpty(),
        onOpenChapters = onOpenChapters,
    )
}

@Composable
private fun NowPlayingHost(
    model: NowPlayingModel,
    onOpenSleepTimer: () -> Unit,
    sleepTimerAvailable: Boolean = true,
    chapter: BookChapter? = null,
    chaptersAvailable: Boolean = false,
    onOpenChapters: () -> Unit = {},
) {
    val modelState by model.state.collectAsStateWithLifecycle()
    // Passed on as a lambda and only read while drawing: otherwise the 500 ms tick recomposes the whole view.
    val position = model.positionMs.collectAsStateWithLifecycle()
    // Before the first chapter or after the last one (the chapters don't cover the whole book) the ring shows the whole book;
    // otherwise it would stand at 0 or 100 % there. Recomposes only when this changes, not per tick.
    val insideChapter by remember(chapter) {
        derivedStateOf { chapter != null && position.value >= chapter.startMs && position.value < chapter.endMs }
    }
    // For books with chapters the ring only applies to the current chapter; position and length of the models are book times.
    val window = ringWindow(modelState.spoken, chapter.takeIf { insideChapter })
    val state = if (window != null) modelState.copy(durationMs = window.durationMs) else modelState
    val positionMs = remember(position, window) {
        if (window != null) { { window.toRing(position.value) } } else { { position.value } }
    }
    val cover by model.cover.collectAsStateWithLifecycle()
    val volume by model.volume.collectAsStateWithLifecycle()
    val volumeVisible by model.volumeVisible.collectAsStateWithLifecycle()
    val seedColor by model.seedColor.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    // The badge shows whole minutes: read only inside derivedStateOf and rounded up to the minute, the 1 s tick of the timer
    // recomposes the view once a minute.
    val sleepTimer = model.sleepTimerRemainingMs.collectAsStateWithLifecycle()
    val sleepTimerRemainingMs by remember(sleepTimer) {
        derivedStateOf { sleepTimer.value?.let { minutesLeft(it) * MS_PER_MINUTE } }
    }
    val bookmarksAvailable by model.bookmarksAvailable.collectAsStateWithLifecycle()
    val mixAvailable by model.mixAvailable.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // If a timer is running, a tap turns it off; otherwise it opens the selection.
    val onSleepTimer = { if (sleepTimerRemainingMs != null) model.cancelSleepTimer() else onOpenSleepTimer() }
    // One bookmark and one mix at a time: the phone's answer takes up to a few seconds, and a second tap meanwhile added a second
    // bookmark or started the mix again.
    var bookmarkPending by remember { mutableStateOf(false) }
    var mixPending by remember { mutableStateOf(false) }
    val onBookmark: () -> Unit = {
        if (!bookmarkPending) {
            bookmarkPending = true
            scope.launch {
                try {
                    Toast.makeText(context, bookmarkToast(model.addBookmark()), Toast.LENGTH_SHORT).show()
                } finally {
                    bookmarkPending = false
                }
            }
        }
    }
    val buttons = playerButtons(state, sleepTimerAvailable, sleepTimerRemainingMs != null, chaptersAvailable, bookmarksAvailable,
        model::toggleShuffle, model::cycleRepeat, onSleepTimer, onBookmark, onOpenChapters)
    // The page indicator takes room of its own: first without it, otherwise it alone could push a button onto the page it announces.
    val roomAlone = rememberSecondaryCenters(buttons.size, pageIndicator = false).size
    val roomWithIndicator = rememberSecondaryCenters(buttons.size, pageIndicator = true).size
    val canStartMix = mixAvailable && state.spoken == null
    val secondPage = state.hasMedia && hasSecondPage(buttons.size, roomAlone, canStartMix)
    val hiddenButtons = if (secondPage) buttons - shownButtons(buttons, roomWithIndicator) { it.sleepTimer }.toSet() else emptyList()
    val pageCount = if (secondPage) PLAYER_PAGES else 1
    val pagerState = rememberPagerState(pageCount = { pageCount })
    AlbumColorTheme(seedColor) {
        // Second page, a swipe to the left: what is not on the first one (U8).
        HorizontalPagerScaffold(
            pagerState = pagerState,
            // A single dot would suggest that there is something to swipe to.
            pageIndicator = if (pageCount > 1) ({ PlayerPageIndicator(pagerState) }) else null,
        ) {
            HorizontalPager(
                state = pagerState,
                flingBehavior = PagerDefaults.snapFlingBehavior(
                    state = pagerState,
                    maxFlingPages = 1,
                    snapPositionalThreshold = PagerScaffoldDefaults.HighSnapPositionalThreshold,
                    snapAnimationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                ),
                // The crown keeps changing the volume on the first page and scrolls the list on the second.
                rotaryScrollableBehavior = null,
            ) { page ->
                AnimatedPage(pageIndex = page, pagerState = pagerState) {
                    if (page == 0) {
                        PlayerPage(state, positionMs, cover, volume, volumeVisible, sleepTimerAvailable, sleepTimerRemainingMs, onSleepTimer,
                            chapter, chaptersAvailable, onOpenChapters, bookmarksAvailable, onBookmark, model, window, notice,
                            crownActive = pagerState.currentPage == 0, pageIndicator = pageCount > 1)
                    } else {
                        PlayerExtrasPage(
                            buttons = hiddenButtons.map { button ->
                                // Its confirmation belongs to the player, as for the mix.
                                if (button.descriptionRes != R.string.player_bookmark) return@map button
                                button.copy(onClick = {
                                    scope.launch { pagerState.animateScrollToPage(0) }
                                    onBookmark()
                                })
                            },
                            sleepTimerMinutes = sleepTimerRemainingMs?.let { minutesLeft(it) },
                            mixAvailable = canStartMix,
                            onMix = {
                                scope.launch {
                                    pagerState.animateScrollToPage(0)
                                }
                                if (!mixPending) {
                                    mixPending = true
                                    scope.launch {
                                        try {
                                            mixToast(context, model.startMix())?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                                        } finally {
                                            mixPending = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The dots at the bottom: always on the first page, where nothing lies below them; on the second page only while swiping, otherwise they
 * would cover the text of its list (WO-V16).
 */
@Composable
private fun PlayerPageIndicator(pagerState: PagerState) {
    val visible by remember(pagerState) { derivedStateOf { pagerState.settledPage == 0 || pagerState.isScrollInProgress } }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "page indicator")
    HorizontalPageIndicator(pagerState, Modifier.graphicsLayer { this.alpha = alpha })
}

/** The first page: now playing itself. */
@Composable
private fun PlayerPage(
    state: PlayerState,
    positionMs: () -> Long,
    cover: android.graphics.Bitmap?,
    volume: Float,
    volumeVisible: Boolean,
    sleepTimerAvailable: Boolean,
    sleepTimerRemainingMs: Long?,
    onSleepTimer: () -> Unit,
    chapter: BookChapter?,
    chaptersAvailable: Boolean,
    onOpenChapters: () -> Unit,
    bookmarksAvailable: Boolean,
    onBookmark: () -> Unit,
    model: NowPlayingModel,
    window: RingWindow?,
    notice: Int?,
    crownActive: Boolean,
    pageIndicator: Boolean,
) {
    val context = LocalContext.current
    NowPlayingContent(
        state = state,
        positionMs = positionMs,
        cover = cover,
        volume = volume,
        volumeVisible = volumeVisible,
        sleepTimerAvailable = sleepTimerAvailable,
        sleepTimerRemainingMs = sleepTimerRemainingMs,
        onSleepTimer = onSleepTimer,
        chapterTitle = chapter?.title,
        chaptersAvailable = chaptersAvailable,
        onChapters = onOpenChapters,
        bookmarksAvailable = bookmarksAvailable,
        onBookmark = onBookmark,
        onPrevious = model::previous,
        onPlayPause = model::togglePlayPause,
        onNext = model::next,
        onSkipBack = model::skipBack,
        onSkipForward = model::skipForward,
        onShuffle = model::toggleShuffle,
        onRepeat = model::cycleRepeat,
        onOutput = { openBluetoothSettings(context) },
        onCrown = model::onCrown,
        onSeek = { ms -> model.seekTo(window?.toBook(ms) ?: ms) },
        chapterRing = window != null,
        notice = notice,
        crownActive = crownActive,
        pageIndicator = pageIndicator,
    )
}

/** The confirmation after "Add bookmark". */
@StringRes
internal fun bookmarkToast(outcome: BookmarkOutcome): Int = when (outcome) {
    BookmarkOutcome.ON_PHONE -> R.string.player_bookmark_added
    BookmarkOutcome.SAVED -> R.string.player_bookmark_saved
    BookmarkOutcome.FAILED -> R.string.player_bookmark_failed
    BookmarkOutcome.NO_ANSWER -> R.string.remote_no_answer
}

/** The confirmation after "Start mix"; `null` if there is nothing to say (no song any more, or a newer tap took over). */
internal fun mixToast(context: Context, start: WatchMixStart): String? = when (start) {
    is WatchMixStart.OnPhone -> when (start.start) {
        null -> context.getString(R.string.remote_no_answer)
        is MixStart.Queued -> context.getString(R.string.player_mix_sent)
        MixStart.Empty -> context.getString(R.string.player_mix_empty_phone)
        MixStart.Failed -> context.getString(R.string.player_mix_not_sent)
        MixStart.NotStarted -> null
    }
    is WatchMixStart.OnWatch -> when (val result = start.start) {
        // Shorter than the phone's text: a toast on a small round watch has two lines.
        is MixStart.Queued -> context.resources.getQuantityString(R.plurals.player_mix_queued, result.count, result.count)
        MixStart.Empty -> context.getString(R.string.player_mix_empty)
        MixStart.Failed -> context.getString(R.string.player_mix_not_sent)
        MixStart.NotStarted -> null
    }
}

@Composable
internal fun NowPlayingContent(
    state: PlayerState,
    positionMs: () -> Long,
    cover: android.graphics.Bitmap?,
    volume: Float,
    volumeVisible: Boolean,
    sleepTimerAvailable: Boolean,
    sleepTimerRemainingMs: Long?,
    onSleepTimer: () -> Unit,
    chapterTitle: String?,
    chaptersAvailable: Boolean,
    onChapters: () -> Unit,
    bookmarksAvailable: Boolean,
    onBookmark: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onOutput: () -> Unit,
    onCrown: (Float) -> Unit,
    onSeek: (Long) -> Unit,
    chapterRing: Boolean = false,
    notice: Int? = null,
    /** `false` while the second page is shown: then its list gets the crown. */
    crownActive: Boolean = true,
    /** The dots of the page indicator stand at the bottom edge. */
    pageIndicator: Boolean = false,
) {
    val duration = state.durationMs
    val spoken = state.spoken
    var dragProgress by remember { mutableStateOf<Float?>(null) }
    var seekTarget by remember { mutableStateOf<Long?>(null) }
    val currentPositionMs by rememberUpdatedState(positionMs)
    // After releasing, the display stays at the target until the player has caught up (the position is only read every 500 ms),
    // for at most SEEK_HOLD_MAX_MS.
    LaunchedEffect(seekTarget) {
        val target = seekTarget ?: return@LaunchedEffect
        withTimeoutOrNull(SEEK_HOLD_MAX_MS) {
            snapshotFlow { currentPositionMs() }.first { abs(it - target) < SEEK_SETTLE_MS }
        }
        seekTarget = null
    }
    val shownPositionMs: () -> Long = remember(duration) {
        { dragProgress?.let { (it * duration).toLong() } ?: seekTarget ?: currentPositionMs() }
    }
    val focusRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    // On a screen change the field loses focus again right away (the list before it is torn down); without focus
    // the crown never gets through. Hence request it again after every loss.
    LaunchedEffect(hasFocus, crownActive) {
        if (!hasFocus && crownActive) {
            delay(FOCUS_RETRY_MS)
            focusRequester.requestFocus()
        }
    }
    // Looks like the watch's own player otherwise: the phone symbol next to the clock tells them apart (U1).
    ScreenScaffold(timeText = if (LocalPhonePage.current) ({ PhoneTimeText() }) else null) {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent {
                    onCrown(it.verticalScrollPixels)
                    true
                }
                .focusRequester(focusRequester)
                .onFocusChanged { hasFocus = it.isFocused }
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            CoverBackground(cover)
            // Drawn before the controls: touches on the buttons go to the buttons, not to the ring.
            SeekRing(
                positionMs = shownPositionMs,
                durationMs = duration,
                positionLabel = stringResource(
                    when {
                        chapterRing -> R.string.player_position_chapter
                        spoken != null -> R.string.player_position_spoken
                        else -> R.string.player_position
                    },
                ),
                playing = state.isPlaying,
                dragging = dragProgress != null,
                onPreview = { dragProgress = it },
                onSeek = { ms ->
                    seekTarget = ms
                    onSeek(ms)
                },
                modifier = Modifier.fillMaxSize(),
            )
            val current = state.current
            val sizes = rememberPlayerButtonSizes()
            Column(
                modifier = Modifier.fillMaxSize().padding(COVER_INSET),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Equal space above and below (weight 1 each): this way the controls, and with them play/pause, sit exactly in the center of the circle.
                val chapterLine = chapterTitle?.takeIf { spoken != null }
                val titleLine = current?.title ?: spoken?.title ?: stringResource(R.string.player_nothing)
                val lastLine = when {
                    notice != null -> stringResource(notice)
                    state.outputSuppressed -> stringResource(R.string.player_no_output)
                    else -> current?.artist ?: spoken?.author.orEmpty()
                }
                // Children: [chapter,] title, artist or hint. Without output the hint is the most important, otherwise the title.
                val priority = when {
                    chapterLine == null -> if (state.outputSuppressed || notice != null) listOf(1, 0) else listOf(0, 1)
                    state.outputSuppressed || notice != null -> listOf(2, 1, 0)
                    else -> listOf(1, 0, 2)
                }
                val chapterStyle = MaterialTheme.typography.labelSmall
                val lastLineStyle = MaterialTheme.typography.bodySmall
                val large = TitleLook(MaterialTheme.typography.titleMedium, sizes.textGap)
                val small = TitleLook(MaterialTheme.typography.titleSmall, TIGHT_TEXT_GAP)
                val title = titleLook(large, small) { look ->
                    val styles = listOfNotNull(chapterStyle.takeIf { chapterLine != null }, look.style, lastLineStyle)
                    val texts = listOfNotNull(chapterLine, titleLine, lastLine)
                    TextStackPlan(styles, priority.filter { texts[it].isNotEmpty() }.ifEmpty { priority.take(1) }, sizes.play / 2 + look.gap)
                }
                RoundTextStack(
                    bottomToCenter = sizes.play / 2 + title.gap,
                    priority = priority,
                    // Without output the whole text area opens the Bluetooth settings, not just the one-line hint: the hint alone was
                    // only 14 to 18 dp high, the area is at least 50 dp even on a 192 dp watch (WO-V2: 48 dp touch targets).
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .then(
                            if (state.outputSuppressed && notice == null) {
                                Modifier.clickable(onClickLabel = stringResource(R.string.player_output), onClick = onOutput)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = TEXT_PADDING)
                        .padding(bottom = title.gap),
                ) {
                    if (chapterLine != null) {
                        Text(
                            chapterLine,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = chapterStyle,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    // A long title scrolls through once (U8); the next one starts from the beginning.
                    key(titleLine) {
                        MarqueeTitle(titleLine, title.style)
                    }
                    if (notice != null || state.outputSuppressed) {
                        // A hint is the only explanation there is: with a large font it scrolls through once as well.
                        key(lastLine) { MarqueeTitle(lastLine, lastLineStyle) }
                    } else {
                        Text(
                            lastLine,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = lastLineStyle,
                        )
                    }
                }
                PlaybackLeftToRight {
                    Row(
                        // May be wider than the column (the cover), as long as it stays inside the ring. Otherwise the right button is
                        // squeezed and play/pause leaves the center (WO-V16).
                        modifier = Modifier.wrapContentWidth(unbounded = true),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(sizes.gap),
                    ) {
                        if (spoken != null) {
                            val back = spoken.seek.backSeconds
                            SeekButton(R.drawable.ic_replay, back, pluralStringResource(R.plurals.player_skip_back, back, back), sizes.skip, onSkipBack)
                        } else {
                            SkipButton(R.drawable.ic_skip_previous, R.string.player_previous, sizes.skip, onPrevious)
                        }
                        // Waiting for headphones is a start that can be called off: pause, not play (review4 T60).
                        PlayPauseButton(playing = state.isPlaying || state.outputSuppressed, sizes.play, onPlayPause)
                        if (spoken != null) {
                            val forward = spoken.seek.forwardSeconds
                            SeekButton(
                                R.drawable.ic_forward,
                                forward,
                                pluralStringResource(R.plurals.player_skip_forward, forward, forward),
                                sizes.skip,
                                onSkipForward,
                            )
                        } else {
                            SkipButton(R.drawable.ic_skip_next, R.string.player_next, sizes.skip, onNext)
                        }
                    }
                }
                // Same weight as the text above: play/pause stays exactly in the center. The small buttons are placed over the whole
                // screen ([SecondaryButtons]), so that on a round watch they can follow the circle.
                Spacer(Modifier.weight(1f))
            }
            val buttons = playerButtons(state, sleepTimerAvailable, sleepTimerRemainingMs != null, chaptersAvailable, bookmarksAvailable,
                onShuffle, onRepeat, onSleepTimer, onBookmark, onChapters)
            SecondaryButtons(
                buttons = buttons,
                sleepTimerMinutes = sleepTimerRemainingMs?.let { minutesLeft(it) },
                modifier = Modifier.fillMaxSize(),
                pageIndicator = pageIndicator,
            )
            if (dragProgress != null) PlaybackLeftToRight { PositionIndicator(shownPositionMs, duration) }
            if (volumeVisible) VolumeIndicator(volume)
        }
    }
}

/** The small buttons below play/pause in their order; what has no room there is on the second page ([PlayerExtrasPage]). */
private fun playerButtons(
    state: PlayerState,
    sleepTimerAvailable: Boolean,
    sleepTimerRunning: Boolean,
    chaptersAvailable: Boolean,
    bookmarksAvailable: Boolean,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onSleepTimer: () -> Unit,
    onBookmark: () -> Unit,
    onChapters: () -> Unit,
): List<SmallButton> = buildList {
    val spoken = state.spoken != null
    if (!spoken) {
        add(SmallButton(R.drawable.ic_shuffle, R.string.player_shuffle, onShuffle, active = state.shuffle, toggle = true))
        // Cycles as on the phone: off → all → track; the description names the state.
        add(
            SmallButton(
                if (state.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
                when (state.repeatMode) {
                    Player.REPEAT_MODE_ONE -> R.string.player_repeat_one
                    Player.REPEAT_MODE_ALL -> R.string.player_repeat_all
                    else -> R.string.player_repeat_off
                },
                onRepeat,
                active = state.repeatMode != Player.REPEAT_MODE_OFF,
            ),
        )
    }
    if (sleepTimerAvailable) {
        add(SmallButton(R.drawable.ic_bedtime, R.string.sleep_timer_title, onSleepTimer, active = sleepTimerRunning, sleepTimer = true))
    }
    if (spoken && bookmarksAvailable) add(SmallButton(R.drawable.ic_bookmark_add, R.string.player_bookmark, onBookmark))
    if (spoken && chaptersAvailable) add(SmallButton(R.drawable.ic_list, R.string.player_chapters, onChapters))
}

/** A small button below play/pause ([PillButton]); [sleepTimer] marks the one that shows the timer's remaining minutes. */
internal data class SmallButton(
    val iconRes: Int,
    val descriptionRes: Int,
    val onClick: () -> Unit,
    val active: Boolean = false,
    val toggle: Boolean = false,
    val sleepTimer: Boolean = false,
)

/** The button sizes for this watch ([playerButtonSizes]). */
@Composable
private fun rememberPlayerButtonSizes(): PlayerButtonSizes {
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return remember(screen, density) { playerButtonSizes(with(density) { min(screen.width, screen.height).toDp() }) }
}

/**
 * The small buttons below play/pause over the whole screen, placed by [placeSecondaryButtons] on an arc along the lower edge. While a
 * sleep timer is running, its button shows the remaining minutes ([sleepTimerMinutes]) instead of its icon. With [pageIndicator]
 * they stay above its dots.
 */
@Composable
internal fun SecondaryButtons(
    buttons: List<SmallButton>,
    sleepTimerMinutes: Int?,
    modifier: Modifier = Modifier,
    pageIndicator: Boolean = false,
) {
    val sizes = rememberPlayerButtonSizes()
    val centers = rememberSecondaryCenters(buttons.size, pageIndicator)
    val minutesLabel = sleepTimerMinutes?.let { stringResource(R.string.sleep_timer_badge, it) }
    Layout(
        content = {
            shownButtons(buttons, centers.size) { it.sleepTimer }.forEach { button ->
                PillButton(
                    button,
                    sizes,
                    minutes = sleepTimerMinutes.takeIf { button.sleepTimer },
                    minutesLabel = minutesLabel.takeIf { button.sleepTimer },
                )
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints()) }
        val centerX = constraints.maxWidth / 2f
        val centerY = constraints.maxHeight / 2f
        // Relative: in right-to-left languages the buttons are mirrored like a row would be (review6 9.19 R15).
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEachIndexed { index, placeable ->
                val center = centers[index]
                placeable.placeRelative(
                    (centerX + center.x - placeable.width / 2f).roundToInt(),
                    (centerY + center.y - placeable.height / 2f).roundToInt(),
                )
            }
        }
    }
}

/** Where [count] small buttons stand on this watch ([placeSecondaryButtons]); fewer places than [count] if there is no room for all. */
@Composable
private fun rememberSecondaryCenters(count: Int, pageIndicator: Boolean): List<Offset> {
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val sizes = rememberPlayerButtonSizes()
    return remember(count, screen, density, sizes, pageIndicator) {
        with(density) {
            val radius = min(screen.width, screen.height) / 2f
            placeSecondaryButtons(
                count = count,
                geometry = SecondaryGeometry(
                    ringRadius = radius - RING_STROKE.toPx() - SECONDARY_RING_GAP.toPx(),
                    bottom = if (pageIndicator) radius - PAGE_INDICATOR_HEIGHT.toPx() else radius,
                    playHalf = sizes.play.toPx() / 2,
                    skipCenterX = sizes.skipCenterX.toPx(),
                    skipHalfWidth = sizes.skip.width.toPx() / 2,
                    skipHalfHeight = sizes.skip.height.toPx() / 2,
                    width = sizes.pill.width.toPx(),
                    height = sizes.pill.height.toPx(),
                    touchSize = SECONDARY_TOUCH_SIZE.toPx(),
                    arcDrop = SECONDARY_ARC_DROP.toPx(),
                ),
            )
        }
    }
}

/** The title's text style and the space between the lines and the controls. */
private data class TitleLook(val style: TextStyle, val gap: Dp)

/** The styles of the lines above the controls from top to bottom, which of them matter most, and where the lowest one ends. */
private data class TextStackPlan(val styles: List<TextStyle>, val priority: List<Int>, val bottomToCenter: Dp)

/** [large], unless [small] keeps a line on the screen that would otherwise have no room (small watch or large font). */
@Composable
private fun titleLook(large: TitleLook, small: TitleLook, plan: (TitleLook) -> TextStackPlan): TitleLook {
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val (largePlan, smallPlan) = plan(large) to plan(small)
    val fitsLarge = remember(largePlan, smallPlan, screen, density, measurer) {
        fun lines(plan: TextStackPlan): Set<Int> {
            val heights = plan.styles.map { measurer.measure("X", it, maxLines = 1).size.height }
            return density.shownLines(heights, plan.priority, plan.bottomToCenter, screen)
        }
        lines(largePlan) == lines(smallPlan)
    }
    return if (fitsLarge) large else small
}

/** Width of the cover circle at the distance [fromCenter] above its center. */
private fun Density.coverWidthAt(fromCenter: Float, screen: IntSize): Int {
    val radius = min(screen.width, screen.height) / 2f - COVER_INSET.toPx()
    return (2 * sqrt((radius * radius - fromCenter * fromCenter).coerceAtLeast(0f))).toInt()
}

/** Which of the lines with [heights] fit above the controls; see [RoundTextStack]. */
private fun Density.shownLines(heights: List<Int>, priority: List<Int>, bottomToCenter: Dp, screen: IntSize): Set<Int> {
    // The top line is the narrowest; if it fits, all below it fit.
    fun fits(lines: Collection<Int>): Boolean {
        val top = bottomToCenter.toPx() + lines.sumOf { heights[it] }
        return screen.height / 2f - top >= TIME_TEXT_RESERVE.toPx() && coverWidthAt(top, screen) >= MIN_LINE_WIDTH.roundToPx()
    }
    val shown = mutableSetOf(priority.first())
    for (index in priority.drop(1)) {
        if (fits(shown + index)) shown += index
    }
    return shown
}

/**
 * The lines above the controls, stacked from bottom to top; the lowest ends [bottomToCenter] above the screen center.
 * Each line only gets the width the round cover allows at its height, whatever the configuration says about the screen (see
 * [SecondaryGeometry]). With large font or a small watch (WO-V1, WO-V16), lines that would reach into the clock or become narrower
 * than [MIN_LINE_WIDTH] are dropped: [priority] lists the children by importance, the first always stays. Empty lines (e.g. without
 * artist) take no space.
 */
@Composable
private fun RoundTextStack(
    bottomToCenter: Dp,
    priority: List<Int>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val screen = LocalWindowInfo.current.containerSize
    Layout(content, modifier) { measurables, constraints ->
        val heights = measurables.map { it.maxIntrinsicHeight(constraints.maxWidth) }
        val lines = priority.filter { measurables[it].maxIntrinsicWidth(Constraints.Infinity) > 0 }.ifEmpty { priority.take(1) }
        val shown = shownLines(heights, lines, bottomToCenter, screen)
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else shown.sumOf { heights[it] }
        var stacked = 0
        val placed = shown.sortedDescending().map { index ->
            stacked += heights[index]
            val width = coverWidthAt(bottomToCenter.toPx() + stacked, screen).coerceAtLeast(MIN_LINE_WIDTH.roundToPx()).coerceAtMost(constraints.maxWidth)
            measurables[index].measure(Constraints(maxWidth = width)) to height - stacked
        }
        layout(constraints.maxWidth, height) {
            placed.forEach { (placeable, y) -> placeable.placeRelative((constraints.maxWidth - placeable.width) / 2, y) }
        }
    }
}

/**
 * [ProgressRing] with dragging and accessibility. The ring only reads the position while drawing; it only recomposes when
 * the announced second changes.
 */
@Composable
private fun SeekRing(
    positionMs: () -> Long,
    durationMs: Long,
    positionLabel: String,
    playing: Boolean,
    dragging: Boolean,
    onPreview: (Float?) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentPositionMs by rememberUpdatedState(positionMs)
    val second by remember { derivedStateOf { currentPositionMs() / 1000 } }
    // Not every second: TalkBack reads each change while the ring has its focus.
    val spokenPosition = remember { SpokenPosition() }
    val spokenMs = spokenPosition.next(second * 1000, playing, dragging)
    val arc = if (LocalPhonePage.current) RingArc.PHONE else RingArc.WATCH
    ProgressRing(
        progress = { if (durationMs > 0) (currentPositionMs().toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
        arc = arc,
        modifier = modifier
            .ringSeek(
                enabled = durationMs > 0,
                arc = arc,
                bandWidth = SEEK_BAND_WIDTH,
                onPreview = onPreview,
                onSeek = { target -> onSeek((target * durationMs).toLong()) },
            )
            .semantics {
                contentDescription = positionLabel
                stateDescription = "${formatPosition(spokenMs)} / ${formatPosition(durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    if (durationMs > 0) (spokenMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    0f..1f,
                )
                setProgress { target ->
                    val seekMs = spokenStepTarget((target.coerceIn(0f, 1f) * durationMs).toLong(), spokenMs, currentPositionMs(), durationMs)
                    spokenPosition.seekTo(seekMs)
                    onSeek(seekMs)
                    true
                }
            },
    )
}

/** Ring around the edge with a gap at the top (Wear concept 11); [progress] fills it clockwise and is only read while drawing. */
@Composable
private fun ProgressRing(progress: () -> Float, arc: RingArc, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainer
    val indicatorColor = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val stroke = RING_STROKE.toPx()
        val topLeft = Offset(stroke / 2, stroke / 2)
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val style = Stroke(width = stroke, cap = StrokeCap.Round)
        drawArc(trackColor, arc.startAngle, arc.sweep, false, topLeft, arcSize, style = style)
        val fraction = progress()
        if (fraction > 0f) {
            drawArc(indicatorColor, arc.startAngle, arc.sweep * fraction, false, topLeft, arcSize, style = style)
        }
    }
}

/**
 * The cover as background: large, only slightly blurred, darkened and fading softly to black toward the edge, with a gap to the ring.
 * Bright covers are darkened further, so that the title lines (white and in the accent color) keep 4.5:1 and the icons of the
 * translucent small buttons 3:1 ([coverDimFor], W1).
 */
@Composable
private fun CoverBackground(cover: android.graphics.Bitmap?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val textLuminance = min(colors.primary.luminance(), colors.onBackground.luminance())
    // Computed right away, not in the background: otherwise a bright cover would flash up undarkened for a moment. A 40 px
    // sample once per cover.
    val coverLuminance = remember(cover) { cover?.let(::brightestBandLuminance) }
    val dim = coverLuminance?.let { coverDimFor(it, textLuminance) } ?: MIN_COVER_DIM
    Box(modifier.fillMaxSize().padding(COVER_INSET).clip(CircleShape)) {
        if (cover != null) {
            Image(
                bitmap = cover.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // Unbounded: otherwise the blur fades to transparency at the edges of the image.
                modifier = Modifier.fillMaxSize().blur(COVER_BLUR, BlurredEdgeTreatment.Unbounded),
            )
            // Darken: title and buttons must stay readable on bright covers too.
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            // Soft to black toward the outside: the cover does not end at a hard edge but blends into the black background.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(COVER_FADE_START to Color.Transparent, 1f to Color.Black),
                ),
            )
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow))
        }
    }
}

private const val FOCUS_RETRY_MS = 150L

/** Now playing and the list of everything it offers ([PlayerExtrasPage]). */
private const val PLAYER_PAGES = 2
private const val SEEK_SETTLE_MS = 1_500L
private const val SEEK_HOLD_MAX_MS = 2_000L

/** Narrow, so that title lines and buttons lie outside; the ring itself is 5 dp (review4 T61). */
private val SEEK_BAND_WIDTH = 20.dp
private val RING_STROKE = 5.dp

/** Distance of the cover from the edge: ring (5 dp) plus some air so that the cover does not touch the progress ring. */
private val COVER_INSET = 14.dp
private val COVER_BLUR = 3.dp

/** From this fraction of the radius on, the gradient to black begins (at the edge it is fully black). */
private const val COVER_FADE_START = 0.6f
private val TEXT_PADDING = 12.dp

/** Space between the lines and the controls where a larger one would cost a line ([titleLook]). */
private val TIGHT_TEXT_GAP = 2.dp

/** Space for the clock digits at the top; in sp because they grow with the font size. */
private val TIME_TEXT_RESERVE = 20.sp

/**
 * A line above the controls does not get narrower than this, otherwise it is dropped (about half the width of a small watch). It applies
 * to the top line: another line below it should not shorten the title down to a few letters.
 */
private val MIN_LINE_WIDTH = 96.dp

/** The area a small button reacts to (WO-V2, minimum interactive size of the icon buttons). */
private val SECONDARY_TOUCH_SIZE = 48.dp

/** The small buttons keep this distance to the ring. */
private val SECONDARY_RING_GAP = 2.dp

/** The middle one of the small buttons stands this much lower than the outer ones. */
private val SECONDARY_ARC_DROP = 10.dp

/** From the screen edge to the top of [HorizontalPageIndicator]: its edge padding (2 dp) and the dots with their background (12 dp). */
private val PAGE_INDICATOR_HEIGHT = 14.dp

/** Volume bar in the center while the crown is being turned. */
@Composable
private fun VolumeIndicator(volume: Float, modifier: Modifier = Modifier) {
    val percent = (volume * 100).toInt()
    val label = stringResource(R.string.player_volume)
    val value = stringResource(R.string.player_volume_percent, percent)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$label $value" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Box(
            Modifier
                .padding(top = 6.dp)
                .width(VOLUME_BAR_WIDTH)
                .height(VOLUME_BAR_HEIGHT)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.background),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(volume.coerceIn(0f, 1f))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/**
 * Playback controls and positions stay left to right in right-to-left languages too: they follow the direction of time, not of
 * reading (Material, bidirectionality: media controls are not mirrored). The small buttons below ([SecondaryButtons]) do mirror.
 */
@Composable
private fun PlaybackLeftToRight(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}

/**
 * Time while dragging the ring: "1:23 / 3:45", left to right ([PlaybackLeftToRight]). Each time starts with U+200E: with
 * Arabic-Indic digits the slash between the two times would otherwise turn right to left even in a left-to-right line.
 */
@Composable
private fun PositionIndicator(positionMs: () -> Long, durationMs: Long, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        val style = MaterialTheme.typography.titleMedium
        // One line: "10:23:45 / 17:45:12" with large font wrapped on a 192 dp watch; it shrinks down to 12 sp instead (WO-V14).
        // With autoSize the text would take the full width; IntrinsicSize.Max keeps the box as wide as the text.
        BasicText(
            "\u200E${formatPosition(positionMs())} / \u200E${formatPosition(durationMs)}",
            style = style.copy(color = style.color.takeOrElse { LocalContentColor.current }),
            modifier = Modifier.width(IntrinsicSize.Max),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = POSITION_MIN_FONT, maxFontSize = style.fontSize),
        )
    }
}

private val POSITION_MIN_FONT = 12.sp
private val VOLUME_BAR_WIDTH = 110.dp
private val VOLUME_BAR_HEIGHT = 8.dp

/** Colorful sample cover for the preview (gradient with a bright spot, as real covers often have). */
private fun previewCover(): android.graphics.Bitmap {
    val size = 200
    val bitmap = createBitmap(size, size)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(
            0f, 0f, size.toFloat(), size.toFloat(),
            intArrayOf(0xFFE53935.toInt(), 0xFFFFB300.toInt(), 0xFF3949AB.toInt()),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
    canvas.drawCircle(size * 0.3f, size * 0.3f, size * 0.18f, android.graphics.Paint().apply { color = 0xFFFFF8E1.toInt() })
    return bitmap
}

@WearPreviewDevices
@Composable
private fun NowPlayingPreview() {
    MaterialTheme {
        AlbumColorTheme(seedColor = 0xFFE53935.toInt()) {
            NowPlayingContent(
                state = PlayerState(
                    current = QueueEntry(1, "Moonlight", "Night Moth", 1),
                    isPlaying = true,
                    durationMs = 200_000,
                    repeatMode = Player.REPEAT_MODE_OFF,
                ),
                positionMs = { 80_000 },
                cover = previewCover(),
                volume = 0.4f,
                volumeVisible = false,
                sleepTimerAvailable = true,
                sleepTimerRemainingMs = 754_000,
                onSleepTimer = {},
                chapterTitle = null,
                chaptersAvailable = false,
                onChapters = {},
                bookmarksAvailable = false,
                onBookmark = {},
                onPrevious = {},
                onPlayPause = {},
                onNext = {},
                onSkipBack = {},
                onSkipForward = {},
                onShuffle = {},
                onRepeat = {},
                onOutput = {},
                onCrown = {},
                onSeek = {},
            )
        }
    }
}

@WearPreviewDevices
@Composable
private fun NowPlayingBookPreview() {
    MaterialTheme {
        AlbumColorTheme(seedColor = 0xFF3949AB.toInt()) {
            NowPlayingContent(
                state = PlayerState(
                    spoken = SpokenEntry(1, 0, "Test book", "Test author"),
                    isPlaying = false,
                    durationMs = 3_600_000,
                ),
                positionMs = { 1_200_000 },
                cover = previewCover(),
                volume = 0.4f,
                volumeVisible = false,
                sleepTimerAvailable = true,
                sleepTimerRemainingMs = 754_000,
                onSleepTimer = {},
                chapterTitle = "Chapter 3: The Storm",
                chaptersAvailable = true,
                onChapters = {},
                bookmarksAvailable = true,
                onBookmark = {},
                onPrevious = {},
                onPlayPause = {},
                onNext = {},
                onSkipBack = {},
                onSkipForward = {},
                onShuffle = {},
                onRepeat = {},
                onOutput = {},
                onCrown = {},
                onSeek = {},
            )
        }
    }
}

/**
 * The watch's Bluetooth page to connect headphones, closing again once one is connected (Wear extras, as the system's own
 * output switcher does); without such a page a hint instead of a crash (review2 J91).
 */
private fun openBluetoothSettings(context: Context) {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        .putExtra(EXTRA_CONNECTION_ONLY, true)
        .putExtra(EXTRA_CLOSE_ON_CONNECT, true)
        .putExtra(EXTRA_BLUETOOTH_FILTER_TYPE, FILTER_TYPE_AUDIO)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w("NowPlayingScreen", "No Bluetooth settings on this watch", e)
        Toast.makeText(context, R.string.output_settings_missing, Toast.LENGTH_LONG).show()
    }
}

// Extras of the Wear OS Bluetooth settings (documented for `ACTION_BLUETOOTH_SETTINGS` on Wear OS, "Audio" in the guidelines).
private const val EXTRA_CONNECTION_ONLY = "EXTRA_CONNECTION_ONLY"
private const val EXTRA_CLOSE_ON_CONNECT = "EXTRA_CLOSE_ON_CONNECT"
private const val EXTRA_BLUETOOTH_FILTER_TYPE = "android.bluetooth.devicepicker.extra.FILTER_TYPE"
private const val FILTER_TYPE_AUDIO = 1
