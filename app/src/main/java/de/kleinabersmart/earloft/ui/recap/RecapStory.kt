package de.kleinabersmart.earloft.ui.recap

import android.animation.ValueAnimator
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import kotlinx.coroutines.launch
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/** One page of a story: [cover] fills the background, blurred; [content] comes in piece by piece ([storyEnter]). */
class StoryPage(val key: String, val cover: RecapCover? = null, val content: @Composable ColumnScope.() -> Unit)

/** How long a page stays before the next one comes. */
private const val PAGE_MS = 7_000

/** Share of the width on the left where a tap goes back. */
private const val BACK_SHARE = 0.3f

/** The page is the one on screen: its content comes in. */
private val LocalStoryPageActive = compositionLocalOf { true }

/**
 * A story of [pages], dark and full screen: the pages follow on by themselves, a tap goes on (on the left edge back), holding
 * pauses, swiping works too. The last page stays; until then the screen stays on. With TalkBack or without animations nothing
 * moves by itself; buttons at the bottom lead through the pages.
 */
@Composable
fun RecapStory(title: String, pages: List<StoryPage>, onClose: () -> Unit, modifier: Modifier = Modifier) {
    DarkSystemBars()
    EarLoftTheme(darkTheme = true) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            StoryContent(title, pages, onClose, modifier)
        }
    }
}

@Composable
private fun StoryContent(title: String, pages: List<StoryPage>, onClose: () -> Unit, modifier: Modifier) {
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val manual = rememberManualStory()
    var held by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val progress = remember { Animatable(0f) }
    var progressPage by remember { mutableIntStateOf(pager.settledPage) }
    val goTo: (Int) -> Unit = { page -> if (page in pages.indices) scope.launch { pager.animateScrollToPage(page) } }

    val waiting = manual || held || !resumed || pager.isScrollInProgress
    LaunchedEffect(pager.settledPage, waiting) {
        if (progressPage != pager.settledPage) {
            progress.snapTo(0f)
            progressPage = pager.settledPage
        }
        if (waiting) return@LaunchedEffect
        progress.animateTo(1f, tween(((1f - progress.value) * PAGE_MS).toInt(), easing = LinearEasing))
        // Not in this effect: the scroll restarts it, which would cancel the scroll.
        goTo(pager.settledPage + 1)
    }

    // Watching takes longer than most screen timeouts, without a touch.
    val runs = !manual && pager.currentPage < pages.lastIndex
    Box(
        modifier
            .then(if (runs) Modifier.keepScreenOn() else Modifier)
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .pointerInput(pages.size) {
                detectTapGestures(
                    onPress = {
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                    // Holding only pauses: without this, letting go would count as a tap.
                    onLongPress = {},
                    onTap = { goTo(if (it.x < size.width * BACK_SHARE) pager.currentPage - 1 else pager.currentPage + 1) },
                )
            },
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { pages[it].key }) { index ->
            CompositionLocalProvider(LocalStoryPageActive provides (index == pager.currentPage)) {
                StoryPageContent(pages[index], index, manual)
            }
        }
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp)) {
            val position = stringResource(R.string.recap_page, pager.currentPage + 1, pages.size)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).clearAndSetSemantics { contentDescription = position },
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val color = LocalContentColor.current
                pages.forEachIndexed { index, _ ->
                    Box(
                        Modifier.weight(1f).height(3.dp).clip(CircleShape).background(color.copy(alpha = 0.3f)).drawBehind {
                            val done = when {
                                index < progressPage -> 1f
                                index > progressPage -> 0f
                                manual -> 1f
                                else -> progress.value
                            }
                            drawRect(color, size = Size(size.width * done, size.height))
                        },
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(painterResource(DesignR.drawable.ic_close), contentDescription = stringResource(R.string.spoken_close))
                }
            }
        }
        if (manual) {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = { goTo(pager.currentPage - 1) }, enabled = pager.currentPage > 0) {
                    Icon(
                        painterResource(DesignR.drawable.ic_chevron_right),
                        contentDescription = stringResource(R.string.recap_previous),
                        modifier = Modifier.rotate(180f),
                    )
                }
                IconButton(onClick = { goTo(pager.currentPage + 1) }, enabled = pager.currentPage < pages.lastIndex) {
                    Icon(painterResource(DesignR.drawable.ic_chevron_right), contentDescription = stringResource(R.string.setup_next))
                }
            }
        }
    }
}

@Composable
private fun StoryPageContent(page: StoryPage, index: Int, manual: Boolean) {
    val colors = MaterialTheme.colorScheme
    val accents = listOf(colors.primaryContainer, colors.tertiaryContainer, colors.secondaryContainer)
    Box(Modifier.fillMaxSize().clip(RectangleShape).background(Brush.verticalGradient(listOf(accents[index % accents.size], colors.surface)))) {
        // Before Android 12 there is no blur; a sharp cover behind the text would only disturb.
        if (page.cover != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BoxWithConstraints(Modifier.fillMaxSize().clearAndSetSemantics { }) {
                RecapArt(
                    page.cover,
                    Modifier.align(Alignment.Center).fillMaxWidth().scale(1.2f * maxOf(1f, maxHeight / maxWidth)).blur(48.dp),
                    RectangleShape,
                )
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.8f)))))
            }
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 64.dp, bottom = if (manual) 56.dp else 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                content = page.content,
            )
        }
    }
}

/** Fades and slides in once the page is on screen, the higher [order] the later. */
@Composable
fun Modifier.storyEnter(order: Int): Modifier {
    val active = LocalStoryPageActive.current
    val shown = remember { Animatable(0f) }
    LaunchedEffect(active) {
        if (active) shown.animateTo(1f, tween(450, delayMillis = 100 + order * 130, easing = FastOutSlowInEasing)) else shown.snapTo(0f)
    }
    return graphicsLayer {
        alpha = shown.value
        translationY = (1f - shown.value) * 32.dp.toPx()
    }
}

/** Counts from 0 to 1 once the page is on screen. */
@Composable
fun rememberStoryCount(): Float {
    val active = LocalStoryPageActive.current
    val count = remember { Animatable(0f) }
    LaunchedEffect(active) {
        if (active) count.animateTo(1f, tween(1_400, delayMillis = 200, easing = FastOutSlowInEasing)) else count.snapTo(0f)
    }
    return count.value
}

/** Nothing may move by itself: TalkBack is on (reading a page takes as long as it takes), or animations are off. */
@Composable
private fun rememberManualStory(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var touchExploration by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { touchExploration = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    var animations by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    LifecycleResumeEffect(Unit) {
        animations = ValueAnimator.areAnimatorsEnabled()
        onPauseOrDispose { }
    }
    return touchExploration || !animations
}

/** Light icons in the system bars while the story is shown, whatever the app's theme. */
@Composable
private fun DarkSystemBars() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val statusBars = controller.isAppearanceLightStatusBars
        val navigationBars = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose {
            controller.isAppearanceLightStatusBars = statusBars
            controller.isAppearanceLightNavigationBars = navigationBars
        }
    }
}
