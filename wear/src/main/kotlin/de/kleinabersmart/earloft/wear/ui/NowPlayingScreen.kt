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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import de.kleinabersmart.earloft.core.model.BookChapter
import de.kleinabersmart.earloft.core.playback.PlayerState
import de.kleinabersmart.earloft.core.playback.QueueEntry
import de.kleinabersmart.earloft.core.playback.SpokenEntry
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.core.playback.MixStart
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.PagerDefaults
import androidx.wear.compose.foundation.pager.PagerState
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.PagerScaffoldDefaults
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
    // For a book or episode without chapters the second page only repeats the small buttons of the first one; an empty player has
    // nothing to offer there.
    val pageCount = if (!state.hasMedia || (state.spoken != null && !chaptersAvailable)) 1 else PLAYER_PAGES
    val pagerState = rememberPagerState(pageCount = { pageCount })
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
    AlbumColorTheme(seedColor) {
        // Second page, a swipe to the left: everything named, among it what has no room as a small button (mix, chapters).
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
                            state = state,
                            mixAvailable = mixAvailable,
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
                            onShuffle = model::toggleShuffle,
                            onRepeat = model::cycleRepeat,
                            sleepTimerAvailable = sleepTimerAvailable,
                            sleepTimerMinutes = sleepTimerRemainingMs?.let { minutesLeft(it) },
                            onSleepTimer = onSleepTimer,
                            bookmarksAvailable = bookmarksAvailable,
                            onBookmark = {
                                scope.launch { pagerState.animateScrollToPage(0) }
                                onBookmark()
                            },
                            chaptersAvailable = chaptersAvailable,
                            onChapters = onOpenChapters,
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
private fun NowPlayingContent(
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
    ScreenScaffold {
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
                onPreview = { dragProgress = it },
                onSeek = { ms ->
                    seekTarget = ms
                    onSeek(ms)
                },
                modifier = Modifier.fillMaxSize(),
            )
            val current = state.current
            Column(
                modifier = Modifier.fillMaxSize().padding(COVER_INSET),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Equal space above and below (weight 1 each): this way the controls, and with them play/pause, sit exactly in the center of the circle.
                val chapterLine = chapterTitle?.takeIf { spoken != null }
                RoundTextStack(
                    bottomToCenter = PLAY_BUTTON_SIZE / 2,
                    // Children: [chapter,] title, artist or hint. Without output the hint is the most important, otherwise the title.
                    priority = when {
                        chapterLine == null -> if (state.outputSuppressed || notice != null) listOf(1, 0) else listOf(0, 1)
                        state.outputSuppressed || notice != null -> listOf(2, 1, 0)
                        else -> listOf(1, 0, 2)
                    },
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
                        .padding(horizontal = TEXT_PADDING),
                ) {
                    if (chapterLine != null) {
                        Text(
                            chapterLine,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        current?.title ?: spoken?.title ?: stringResource(R.string.player_nothing),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        when {
                            notice != null -> stringResource(notice)
                            state.outputSuppressed -> stringResource(R.string.player_no_output)
                            else -> current?.artist ?: spoken?.author.orEmpty()
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                PlaybackLeftToRight {
                    Row(
                        // May be wider than the column: 172 dp do not fit into the cover of a 192 dp watch (164 dp), but inside the ring.
                        // Otherwise the right button is squeezed and play/pause leaves the center (WO-V16).
                        modifier = Modifier.wrapContentWidth(unbounded = true),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CONTROL_SPACING),
                    ) {
                        if (spoken != null) {
                            val back = spoken.seek.backSeconds
                            SeekButton(R.drawable.ic_replay, back, pluralStringResource(R.plurals.player_skip_back, back, back), onSkipBack)
                        } else {
                            ControlButton(R.drawable.ic_skip_previous, R.string.player_previous, SKIP_BUTTON_SIZE, onPrevious)
                        }
                        // Waiting for headphones is a start that can be called off: pause, not play (review4 T60).
                        val playing = state.isPlaying || state.outputSuppressed
                        ControlButton(
                            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                            if (playing) R.string.player_pause else R.string.player_play,
                            PLAY_BUTTON_SIZE,
                            onPlayPause,
                            active = true,
                        )
                        if (spoken != null) {
                            val forward = spoken.seek.forwardSeconds
                            SeekButton(R.drawable.ic_forward, forward, pluralStringResource(R.plurals.player_skip_forward, forward, forward), onSkipForward)
                        } else {
                            ControlButton(R.drawable.ic_skip_next, R.string.player_next, SKIP_BUTTON_SIZE, onNext)
                        }
                    }
                }
                // Same weight as the text above: play/pause stays exactly in the center. The small buttons are placed over the whole
                // screen ([SecondaryButtons]), so that on a round watch they can follow the circle.
                Spacer(Modifier.weight(1f))
            }
            val buttons = buildList {
                if (spoken == null) {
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
                    add(SmallButton(R.drawable.ic_bedtime, R.string.sleep_timer_title, onSleepTimer, active = sleepTimerRemainingMs != null, sleepTimer = true))
                }
                if (spoken != null && bookmarksAvailable) add(SmallButton(R.drawable.ic_bookmark_add, R.string.player_bookmark, onBookmark))
                if (spoken != null && chaptersAvailable) add(SmallButton(R.drawable.ic_list, R.string.player_chapters, onChapters))
            }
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

/** A small button below play/pause; [sleepTimer] marks the one that can show the timer's remaining minutes. */
internal data class SmallButton(
    val iconRes: Int,
    val descriptionRes: Int,
    val onClick: () -> Unit,
    val active: Boolean = false,
    val toggle: Boolean = false,
    val sleepTimer: Boolean = false,
)

/**
 * The small buttons below play/pause over the whole screen, placed by [placeSecondaryButtons]: a straight row where it fits inside the
 * cover, on small watches an arc along its edge. The remaining minutes of a running sleep timer ([sleepTimerMinutes]) stand below
 * the buttons; where there is no room for them inside the ring and above the [pageIndicator], the sleep timer button shows the number
 * instead of its icon.
 */
@Composable
internal fun SecondaryButtons(
    buttons: List<SmallButton>,
    sleepTimerMinutes: Int?,
    modifier: Modifier = Modifier,
    pageIndicator: Boolean = false,
) {
    val screen = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val badge = sleepTimerMinutes?.let { stringResource(R.string.sleep_timer_badge, it) }
    val badgeStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val badgeSize = badge?.let { measurer.measure(it, badgeStyle).size }
    val placement = remember(buttons.size, screen, density, badgeSize, pageIndicator) {
        with(density) {
            val radius = min(screen.width, screen.height) / 2f
            placeSecondaryButtons(
                count = buttons.size,
                geometry = SecondaryGeometry(
                    coverRadius = radius - COVER_INSET.toPx(),
                    badgeRadius = radius - RING_STROKE.toPx() - BADGE_RING_GAP.toPx(),
                    badgeBottom = if (pageIndicator) radius - PAGE_INDICATOR_HEIGHT.toPx() else radius,
                    playHalf = PLAY_BUTTON_SIZE.toPx() / 2,
                    skipCenterX = (PLAY_BUTTON_SIZE / 2 + CONTROL_SPACING + SKIP_BUTTON_SIZE / 2).toPx(),
                    skipHalf = SKIP_BUTTON_SIZE.toPx() / 2,
                    rowGap = SECONDARY_ROW_GAP.toPx(),
                    spacing = SECONDARY_SPACING.toPx(),
                    clearance = SECONDARY_CLEARANCE.toPx(),
                    maxSize = SECONDARY_BUTTON_SIZE.toPx(),
                    minSize = SECONDARY_BUTTON_MIN_SIZE.toPx(),
                    sizeStep = SECONDARY_SIZE_STEP.toPx(),
                    touchSize = SECONDARY_TOUCH_SIZE.toPx(),
                ),
                badgeHeight = badgeSize?.height?.toFloat() ?: 0f,
                badgeWidth = badgeSize?.width?.toFloat() ?: 0f,
            )
        }
    }
    val size = with(density) { placement.size.toDp() }
    val badgeBelow = badge != null && placement.badgeBelow
    val shown = shownButtons(buttons, placement.centers.size) { it.sleepTimer }
    Layout(
        content = {
            shown.forEach { button ->
                ControlButton(
                    button.iconRes,
                    button.descriptionRes,
                    size,
                    button.onClick,
                    active = button.active,
                    toggle = button.toggle,
                    // No room below: the minutes take the icon's place, the description keeps naming the button.
                    number = sleepTimerMinutes.takeIf { button.sleepTimer && badge != null && !badgeBelow },
                    stateText = badge.takeIf { button.sleepTimer },
                )
            }
            if (badgeBelow) {
                // The sleep timer button already says it (stateText); TalkBack read the minutes twice (review6 9.19 R15).
                Text(badge, style = badgeStyle, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clearAndSetSemantics {})
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints()) }
        val centerX = constraints.maxWidth / 2f
        val centerY = constraints.maxHeight / 2f
        // Relative: in right-to-left languages the buttons are mirrored like a row would be (review6 9.19 R15).
        layout(constraints.maxWidth, constraints.maxHeight) {
            placement.centers.forEachIndexed { index, center ->
                val placeable = placeables[index]
                placeable.placeRelative(
                    (centerX + center.x - placeable.width / 2f).roundToInt(),
                    (centerY + center.y - placeable.height / 2f).roundToInt(),
                )
            }
            if (badgeBelow) {
                val placeable = placeables.last()
                placeable.placeRelative((centerX - placeable.width / 2f).roundToInt(), (centerY + placement.badgeTop).roundToInt())
            }
        }
    }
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
        val centerY = screen.height / 2f
        val textRadius = min(screen.width, screen.height) / 2f - COVER_INSET.toPx()
        val toCenter = bottomToCenter.toPx()
        val heights = measurables.map { it.maxIntrinsicHeight(constraints.maxWidth) }
        // Width at distance d from the center: the chord of the cover circle.
        fun widthAt(d: Float): Int {
            val half = sqrt((textRadius * textRadius - d * d).coerceAtLeast(0f))
            return (2 * half).toInt().coerceAtMost(constraints.maxWidth)
        }
        // The top line is the narrowest; if it fits, all below it fit.
        fun fits(lines: Collection<Int>): Boolean {
            val total = lines.sumOf { heights[it] }
            val topDistance = toCenter + total
            return total <= constraints.maxHeight &&
                centerY - topDistance >= TIME_TEXT_RESERVE.toPx() &&
                widthAt(topDistance) >= MIN_LINE_WIDTH.roundToPx()
        }
        val lines = priority.filter { measurables[it].maxIntrinsicWidth(Constraints.Infinity) > 0 }.ifEmpty { priority.take(1) }
        val shown = mutableSetOf(lines.first())
        for (index in lines.drop(1)) {
            if (fits(shown + index)) shown += index
        }
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else shown.sumOf { heights[it] }
        var stacked = 0
        val placed = shown.sortedDescending().map { index ->
            stacked += heights[index]
            val width = widthAt(toCenter + stacked).coerceAtLeast(MIN_LINE_WIDTH.roundToPx()).coerceAtMost(constraints.maxWidth)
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
    onPreview: (Float?) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentPositionMs by rememberUpdatedState(positionMs)
    val second by remember { derivedStateOf { currentPositionMs() / 1000 } }
    val shownMs = second * 1000
    ProgressRing(
        progress = { if (durationMs > 0) (currentPositionMs().toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
        modifier = modifier
            .ringSeek(
                enabled = durationMs > 0,
                bandWidth = SEEK_BAND_WIDTH,
                onPreview = onPreview,
                onSeek = { target -> onSeek((target * durationMs).toLong()) },
            )
            .semantics {
                contentDescription = positionLabel
                stateDescription = "${formatPosition(shownMs)} / ${formatPosition(durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    if (durationMs > 0) (shownMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    0f..1f,
                )
                setProgress { target ->
                    onSeek((target.coerceIn(0f, 1f) * durationMs).toLong())
                    true
                }
            },
    )
}

/** Ring around the edge with a gap at the top (Wear concept 11); [progress] fills it clockwise and is only read while drawing. */
@Composable
private fun ProgressRing(progress: () -> Float, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainer
    val indicatorColor = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val stroke = RING_STROKE.toPx()
        val topLeft = Offset(stroke / 2, stroke / 2)
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val style = Stroke(width = stroke, cap = StrokeCap.Round)
        drawArc(trackColor, RING_START_ANGLE, RING_SWEEP, false, topLeft, arcSize, style = style)
        val fraction = progress()
        if (fraction > 0f) {
            drawArc(indicatorColor, RING_START_ANGLE, RING_SWEEP * fraction, false, topLeft, arcSize, style = style)
        }
    }
}

/**
 * The cover as background: large, only slightly blurred, darkened and fading softly to black toward the edge, with a gap to the ring.
 * Bright covers are darkened further, so that the title lines (white and in the accent color) keep 4.5:1 ([coverDimFor], W1).
 */
@Composable
private fun CoverBackground(cover: android.graphics.Bitmap?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val textLuminance = min(colors.primary.luminance(), colors.onBackground.luminance())
    // Computed right away, not in the background: otherwise a bright cover would flash up undarkened for a moment. A 40 px
    // sample once per cover.
    val coverLuminance = remember(cover) { cover?.let(::textBandLuminance) }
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

/** Space for the clock digits at the top; in sp because they grow with the font size. */
private val TIME_TEXT_RESERVE = 20.sp

/**
 * A line above the controls does not get narrower than this, otherwise it is dropped (about half the width of a small watch). It applies
 * to the top line: another line below it should not shorten the title down to a few letters.
 */
private val MIN_LINE_WIDTH = 96.dp
private val PLAY_BUTTON_SIZE = 64.dp
private val SKIP_BUTTON_SIZE = 52.dp
private val SEEK_ICON_SIZE = 38.dp

/** The seconds inside the arrow of [SEEK_ICON_SIZE]: below its tip and clear of the circle. */
private val SEEK_NUMBER_SIZE = 11.dp
private val SEEK_NUMBER_OFFSET = 3.25.dp
private val CONTROL_SPACING = 2.dp

/** Shuffle, sleep timer, bookmark and chapters: smaller than the main controls and clearly set apart from them. */
private val SECONDARY_BUTTON_SIZE = 40.dp

/** On a small round watch they get smaller only as far as needed to keep [SECONDARY_CLEARANCE] to the skip buttons, not below this. */
private val SECONDARY_BUTTON_MIN_SIZE = 32.dp
private val SECONDARY_SIZE_STEP = 2.dp
private val SECONDARY_ROW_GAP = 10.dp
private val SECONDARY_SPACING = 8.dp

/** Air between the small buttons and play/pause or the skip buttons when they follow the arc. */
private val SECONDARY_CLEARANCE = 4.dp

/** The area a small button reacts to (WO-V2, minimum interactive size of the icon buttons). */
private val SECONDARY_TOUCH_SIZE = 48.dp

/** The sleep timer's remaining time below the buttons keeps this distance to the ring. */
private val BADGE_RING_GAP = 2.dp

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

/**
 * The sleep timer minutes in place of the icon: a little room to the edge, never smaller than this (WO-V14: important text at
 * least 10 sp). If they don't fit even then, the button keeps its icon; the minutes stay in its state description (W2).
 */
private val NUMBER_PADDING = 2.dp
private val NUMBER_MIN_FONT = 10.sp

/** [active]: filled in the accent color, otherwise muted on the cover. */
@Composable
private fun ControlButton(
    iconRes: Int,
    descriptionRes: Int,
    size: Dp,
    onClick: () -> Unit,
    active: Boolean = false,
    toggle: Boolean = false,
    number: Int? = null,
    stateText: String? = null,
) {
    val description = stringResource(descriptionRes)
    val numberStyle = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val shownNumber = number?.takeIf {
        val smallest = measurer.measure(it.toString(), numberStyle.copy(fontSize = NUMBER_MIN_FONT), maxLines = 1)
        smallest.size.width <= with(density) { (size - NUMBER_PADDING * 2).roundToPx() }
    }
    IconButton(
        onClick = onClick,
        // Otherwise the active state is only recognizable by color; screen readers get it as "selected".
        modifier = Modifier.size(size)
            .then(if (toggle) Modifier.semantics { selected = active } else Modifier)
            .then(if (stateText != null) Modifier.semantics { stateDescription = stateText } else Modifier),
        colors = if (active) IconButtonDefaults.filledIconButtonColors() else IconButtonDefaults.filledTonalIconButtonColors(),
    ) {
        if (shownNumber != null) {
            val style = numberStyle
            BasicText(
                shownNumber.toString(),
                // Read as the button's name; the minutes come with the state description.
                modifier = Modifier.padding(horizontal = NUMBER_PADDING).clearAndSetSemantics { contentDescription = description },
                style = style.copy(color = LocalContentColor.current, textAlign = TextAlign.Center),
                maxLines = 1,
                // Three digits (up to SleepTimer.MAX_MINUTES) in a button of 32 dp were cut off (review6 9.19 R15).
                autoSize = TextAutoSize.StepBased(minFontSize = NUMBER_MIN_FONT, maxFontSize = style.fontSize),
            )
        } else {
            Icon(
                painterResource(iconRes),
                contentDescription = description,
                modifier = Modifier.size(IconButtonDefaults.iconSizeFor(size)),
            )
        }
    }
}

/**
 * Skip back or forward with the number of seconds in the arrow (like in the book player on the phone). The number is part of the icon:
 * it does not grow with the font size, otherwise it runs into the arrow (WO-V1).
 */
@Composable
private fun SeekButton(iconRes: Int, seconds: Int, description: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(SKIP_BUTTON_SIZE),
        colors = IconButtonDefaults.filledTonalIconButtonColors(),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                contentDescription = description,
                // Larger than the other icons: the number has to fit into the arrow's circle.
                modifier = Modifier.size(SEEK_ICON_SIZE),
            )
            val numberSize = with(LocalDensity.current) { SEEK_NUMBER_SIZE.toSp() }
            Text(
                seconds.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = numberSize, lineHeight = numberSize),
                // The number is already in the icon's description; TalkBack should not read it out again.
                modifier = Modifier.offset(y = SEEK_NUMBER_OFFSET).clearAndSetSemantics {},
            )
        }
    }
}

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
