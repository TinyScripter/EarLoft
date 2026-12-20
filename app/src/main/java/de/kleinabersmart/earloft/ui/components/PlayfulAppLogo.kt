package de.kleinabersmart.earloft.ui.components

import android.animation.ValueAnimator
import android.content.res.Resources
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.LocalDarkTheme
import de.kleinabersmart.earloft.ui.components.PremiumCountdown.Step
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * [AppLogo] with a small easter egg. Every tap makes the emblem thump like a speaker cone, sends a ring outward and lets a
 * note rise from the chimney of the house. Tapping on counts down to the "premium version" ([PremiumCountdown]); the
 * unlock ends with a burst of rings and notes and one of the messages that EarLoft is open source and always was complete.
 * The messages go through the snackbar like all others, so TalkBack reads them too. With "Remove animations" only the
 * messages remain.
 *
 * On holidays ([LocalHoliday]) the holiday's particle rises instead of the note; at New Year rockets burst into fireworks,
 * on the space day the finale jumps to hyperspace, on April Fools' Day the notes fall and the logo tips over, and on the
 * app's birthday the unlock tells when EarLoft was first published. On the first holiday logo of the day the animation
 * plays once by itself ([LocalHolidayGreeting]).
 */
@Composable
fun PlayfulAppLogo(modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val resources = LocalResources.current
    val snackbars = LocalSnackbars.current
    val haptics = LocalHapticFeedback.current
    val holiday = LocalHoliday.current
    val greeting = LocalHolidayGreeting.current
    val scope = rememberCoroutineScope()
    val countdown = remember { PremiumCountdown(UNLOCK_MESSAGES.size) }
    val thump = remember { Animatable(1f) }
    val tilt = remember { Animatable(0f) }
    val effects = remember { mutableStateListOf<LogoEffect>() }
    var frameNanos by remember { mutableLongStateOf(0L) }
    val accent = if (LocalDarkTheme.current) LOGO_ORANGE_ON_DARK else LOGO_ORANGE_ON_LIGHT
    val particle = painterResource(logoParticleRes(holiday))

    // Runs only while something is to be drawn; the draw phase reads the frame time, nothing recomposes per frame.
    val running = effects.isNotEmpty()
    LaunchedEffect(running) {
        while (running && effects.isNotEmpty()) {
            withFrameNanos { now ->
                effects.forEach { if (it.start == UNSTARTED) it.start = now + it.delayNanos }
                effects.removeAll { now - it.start > it.durationNanos }
                frameNanos = now
            }
        }
    }

    LaunchedEffect(holiday) {
        if (holiday == null || !ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        delay(GREETING_DELAY)
        if (greeting.claim(LocalDate.now())) {
            effects += greetingEffects(holiday)
            if (holiday == Holiday.APRIL_FOOLS) launch { tipOver(tilt) }
        }
    }

    val onTap: () -> Unit = {
        val step = countdown.tap(SystemClock.uptimeMillis())
        val unlocked = step is Step.Unlocked
        haptics.performHapticFeedback(if (unlocked) HapticFeedbackType.Confirm else HapticFeedbackType.SegmentTick)
        if (ValueAnimator.areAnimatorsEnabled()) {
            scope.launch {
                thump.animateTo(if (unlocked) 1.2f else 1.12f, tween(70, easing = FastOutLinearInEasing))
                thump.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = Spring.StiffnessMedium))
            }
            if (holiday == Holiday.APRIL_FOOLS) scope.launch { if (unlocked) spin(tilt) else tipOver(tilt) }
            effects += if (unlocked) finale(holiday) else tapEffects(holiday)
        }
        when (step) {
            Step.Quiet -> Unit
            is Step.Remaining ->
                snackbars.show(resources.getQuantityString(R.plurals.premium_countdown, step.taps, step.taps))
            is Step.Unlocked -> snackbars.show(
                if (holiday == Holiday.BIRTHDAY) birthdayMessage(resources, LocalDate.now())
                else resources.getString(UNLOCK_MESSAGES[step.variant]),
                SnackbarDuration.Long,
            )
        }
    }

    AppLogo(
        contentScale = contentScale,
        modifier = modifier
            // No ripple: the thump is the feedback. TalkBack reads the logo with "double tap to activate".
            .clickable(interactionSource = null, indication = null, onClick = onTap)
            .drawWithContent {
                drawContent()
                val now = frameNanos
                effects.forEach { it.draw(this, now, accent, particle) }
            }
            .graphicsLayer {
                scaleX = thump.value
                scaleY = thump.value
                rotationZ = tilt.value
                transformOrigin = TransformOrigin(EMBLEM_X / LOGO_WIDTH, EMBLEM_Y / LOGO_HEIGHT)
            },
    )
}

/** "Happy birthday! EarLoft was first published on …": on the app's birthday instead of the premium joke. */
private fun birthdayMessage(resources: Resources, today: LocalDate): String {
    val years = appAgeYears(today)
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
        .withLocale(resources.configuration.locales[0])
        .format(FIRST_RELEASE)
    return resources.getQuantityString(R.plurals.birthday_unlocked, years, years, date)
}

/**
 * April Fools' Day: the logo tips to a random side and wobbles back. Not during the finale's [spin]: it would break the
 * turn off and wind the logo back from wherever it stands.
 */
private suspend fun tipOver(tilt: Animatable<Float, *>) {
    if (tilt.isRunning && tilt.targetValue == SPIN_DEGREES) return
    tilt.animateTo(if (Random.nextBoolean()) 9f else -9f, tween(110, easing = FastOutLinearInEasing))
    tilt.animateTo(0f, spring(dampingRatio = 0.25f, stiffness = Spring.StiffnessLow))
}

/** April Fools' Day finale: one full turn. */
private suspend fun spin(tilt: Animatable<Float, *>) {
    tilt.animateTo(SPIN_DEGREES, tween(900, easing = FastOutSlowInEasing))
    tilt.snapTo(0f)
}

private const val SPIN_DEGREES = 360f

/** A ring and the holiday's particle leaning to a random side; at New Year a rocket instead. */
private fun tapEffects(holiday: Holiday?): List<LogoEffect> = listOf(
    LogoEffect.Ring(delayNanos = 0L),
    if (holiday == Holiday.NEW_YEAR) rocket(delayNanos = 40 * MS) else LogoEffect.Particle(
        delayNanos = 40 * MS,
        drift = Random.nextFloat() * 0.3f - 0.15f,
        rise = 0.55f,
        particleSize = 0.24f,
        tint = holiday.tint(),
        falls = holiday == Holiday.APRIL_FOOLS,
    ),
)

/** Three rings one after another and a fan of particles; fireworks at New Year, hyperspace on the space day. */
private fun finale(holiday: Holiday?): List<LogoEffect> {
    val rings = List(3) { LogoEffect.Ring(delayNanos = it * 140 * MS) }
    return when (holiday) {
        Holiday.NEW_YEAR -> rings + List(FINALE_ROCKETS) { rocket(delayNanos = (it * 170 + Random.nextInt(60)) * MS) }
        Holiday.SPACE_DAY -> listOf(LogoEffect.Warp(delayNanos = 0L)) + rings + fan(holiday)
        else -> rings + fan(holiday)
    }
}

/** The once-a-day greeting: a ring and a few particles, or a few rockets at New Year. */
private fun greetingEffects(holiday: Holiday): List<LogoEffect> = when (holiday) {
    Holiday.NEW_YEAR -> List(3) { rocket(delayNanos = it * 260 * MS) }
    else -> listOf(LogoEffect.Ring(delayNanos = 0L)) + List(3) { i ->
        LogoEffect.Particle(
            delayNanos = (60 + i * 200) * MS,
            drift = (i - 1) * 0.25f,
            rise = 0.5f,
            particleSize = 0.22f,
            tint = holiday.tint(),
            falls = holiday == Holiday.APRIL_FOOLS,
        )
    }
}

private fun fan(holiday: Holiday?): List<LogoEffect> = List(FINALE_PARTICLES) { i ->
    val spread = i / (FINALE_PARTICLES - 1f) * 2f - 1f
    LogoEffect.Particle(
        delayNanos = (i * 60 + Random.nextInt(40)) * MS,
        drift = spread * 0.7f,
        rise = 0.45f + Random.nextFloat() * 0.12f,
        particleSize = 0.2f + Random.nextFloat() * 0.08f,
        tint = holiday.tint(),
        falls = holiday == Holiday.APRIL_FOOLS,
    )
}

/** A rocket flying to the upper right, into the sky somewhere above the wordmark. */
private fun rocket(delayNanos: Long) = LogoEffect.Firework(
    delayNanos = delayNanos,
    drift = 0.4f + Random.nextFloat() * 1.8f,
    rise = 0.2f + Random.nextFloat() * 0.06f,
    color = PARTY_COLORS.random(),
    turn = Random.nextFloat() * 2f * PI.toFloat(),
)

/** A random party color for colorful holidays, otherwise null (the logo's orange). */
private fun Holiday?.tint(): Color? = if (this?.colorful == true) PARTY_COLORS.random() else null

/**
 * Something drawn over the logo for a short time. [start] is set on the first frame after it was added (plus
 * [delayNanos]); positions are relative to the logo artwork, so they fit the small header and the large About page alike.
 */
private sealed class LogoEffect(val delayNanos: Long, val durationNanos: Long) {
    var start = UNSTARTED

    fun draw(scope: DrawScope, now: Long, accent: Color, particle: Painter) {
        if (start == UNSTARTED || now < start) return
        val progress = ((now - start).toFloat() / durationNanos).coerceIn(0f, 1f)
        scope.draw(progress, accent, particle)
    }

    protected abstract fun DrawScope.draw(progress: Float, accent: Color, particle: Painter)

    /** Sound wave leaving the emblem. Stays inside the header, which clips to its bounds. */
    class Ring(delayNanos: Long) : LogoEffect(delayNanos, 650 * MS) {
        override fun DrawScope.draw(progress: Float, accent: Color, particle: Painter) {
            val art = artwork()
            val eased = 1f - (1f - progress) * (1f - progress)
            val radius = EMBLEM_RADIUS * art.scale * (1f + 0.55f * eased)
            drawCircle(
                color = accent,
                radius = radius,
                center = art.point(EMBLEM_X, EMBLEM_Y),
                alpha = 0.75f * (1f - progress),
                style = Stroke(width = EMBLEM_RADIUS * art.scale * (0.07f - 0.05f * eased)),
            )
        }
    }

    /**
     * Particle (a note or the holiday's) rising from the chimney like smoke: it sways, leans by [drift] (of the logo
     * height, negative = left), rises by [rise] and fades out before reaching the top of the header. [particleSize] is
     * also a share of the logo height. [tint] overrides the logo's orange; with [falls] it drops through the house instead.
     */
    class Particle(
        delayNanos: Long,
        private val drift: Float,
        private val rise: Float,
        private val particleSize: Float,
        private val tint: Color? = null,
        private val falls: Boolean = false,
    ) : LogoEffect(delayNanos, 1_100 * MS) {
        override fun DrawScope.draw(progress: Float, accent: Color, particle: Painter) {
            val art = artwork()
            val height = LOGO_HEIGHT * art.scale
            val side = particleSize * height * (0.6f + 0.4f * min(1f, progress * 3f))
            val sway = sin(progress * 2f * PI.toFloat() * 1.5f) * 0.04f * height
            val chimney = art.point(CHIMNEY_X, CHIMNEY_TOP)
            val travel = if (falls) -progress * progress else progress
            val center = Offset(chimney.x + drift * height * progress + sway, chimney.y - rise * height * travel)
            val alpha = min(1f, progress * 8f) * (if (progress < 0.5f) 1f else (1f - progress) * 2f)
            translate(center.x - side / 2f, center.y - side / 2f) {
                rotate(degrees = sway / height * 300f + if (falls) 180f else 0f, pivot = Offset(side / 2f, side / 2f)) {
                    with(particle) { draw(Size(side, side), alpha, ColorFilter.tint(tint ?: accent)) }
                }
            }
        }
    }

    /**
     * New Year: a rocket climbs from the chimney by [rise] (of the logo height) while drifting right by [drift] in an arc
     * that levels out, then bursts into a ring of sparks in [color] that sink and fade. [turn] rotates the sparks so no
     * two bursts look alike.
     */
    class Firework(
        delayNanos: Long,
        private val drift: Float,
        private val rise: Float,
        private val color: Color,
        private val turn: Float,
    ) : LogoEffect(delayNanos, 1_400 * MS) {
        override fun DrawScope.draw(progress: Float, accent: Color, particle: Painter) {
            val art = artwork()
            val height = LOGO_HEIGHT * art.scale
            val chimney = art.point(CHIMNEY_X, CHIMNEY_TOP)
            val top = Offset(chimney.x + drift * height, chimney.y - rise * height)
            if (progress < LAUNCH) {
                val q = progress / LAUNCH
                val head = flight(chimney, top, q)
                val tail = flight(chimney, top, q * 0.7f)
                drawLine(color, tail, head, strokeWidth = 0.012f * height, cap = StrokeCap.Round, alpha = 0.5f)
                drawCircle(accent, radius = 0.014f * height, center = head)
                return
            }
            val q = (progress - LAUNCH) / (1f - LAUNCH)
            val eased = 1f - (1f - q) * (1f - q) * (1f - q)
            val radius = 0.17f * height * eased
            val sink = 0.05f * height * q * q
            val alpha = 1f - q * q
            if (q < 0.12f) drawCircle(Color.White, radius = 0.05f * height, center = top, alpha = 1f - q / 0.12f)
            repeat(SPARKS) { k ->
                val angle = turn + k * 2f * PI.toFloat() / SPARKS
                val spark = Offset(top.x + cos(angle) * radius, top.y + sin(angle) * radius + sink)
                val inner = Offset(top.x + cos(angle) * radius * 0.7f, top.y + sin(angle) * radius * 0.7f + sink)
                drawLine(color, inner, spark, strokeWidth = 0.01f * height, cap = StrokeCap.Round, alpha = alpha * 0.6f)
                drawCircle(color, radius = 0.013f * height * (1f - 0.4f * q), center = spark, alpha = alpha)
            }
        }

        /** The rocket's position after [q] of its flight: steadily to the right, quickly up, then leveling out. */
        private fun flight(from: Offset, to: Offset, q: Float): Offset {
            val up = 1f - (1f - q) * (1f - q) * (1f - q)
            return Offset(from.x + (to.x - from.x) * q, from.y + (to.y - from.y) * up)
        }

        private companion object {
            const val LAUNCH = 0.35f
            const val SPARKS = 12
        }
    }

    /** Space day finale: streaks of light rushing out of the emblem like a jump to hyperspace. */
    class Warp(delayNanos: Long) : LogoEffect(delayNanos, 800 * MS) {
        private val angles = FloatArray(STREAKS) { (it + Random.nextFloat() * 0.6f) * 2f * PI.toFloat() / STREAKS }
        private val speeds = FloatArray(STREAKS) { 0.8f + Random.nextFloat() * 0.5f }

        override fun DrawScope.draw(progress: Float, accent: Color, particle: Painter) {
            val art = artwork()
            val radius = EMBLEM_RADIUS * art.scale
            val center = art.point(EMBLEM_X, EMBLEM_Y)
            val alpha = sin(progress * PI.toFloat())
            for (k in 0 until STREAKS) {
                val outer = radius * (0.3f + 2.2f * progress * speeds[k])
                val inner = radius * (0.2f + 1.6f * progress * progress * speeds[k])
                val c = cos(angles[k])
                val s = sin(angles[k])
                drawLine(
                    color = if (k % 3 == 0) accent else WARP_COLOR,
                    start = Offset(center.x + c * inner, center.y + s * inner),
                    end = Offset(center.x + c * outer, center.y + s * outer),
                    strokeWidth = 0.025f * radius,
                    cap = StrokeCap.Round,
                    alpha = alpha,
                )
            }
        }

        private companion object {
            const val STREAKS = 18
        }
    }
}

/** Where the artwork lies in the drawn bounds: scaled to fit and centered like [ContentScale.Fit]. */
private class Artwork(val scale: Float, val origin: Offset) {
    fun point(x: Float, y: Float) = Offset(origin.x + x * scale, origin.y + y * scale)
}

private fun DrawScope.artwork(): Artwork {
    val scale = min(size.width / LOGO_WIDTH, size.height / LOGO_HEIGHT)
    return Artwork(scale, Offset((size.width - LOGO_WIDTH * scale) / 2f, (size.height - LOGO_HEIGHT * scale) / 2f))
}

private val UNLOCK_MESSAGES = listOf(
    R.string.premium_unlocked_1,
    R.string.premium_unlocked_2,
    R.string.premium_unlocked_3,
    R.string.premium_unlocked_4,
    R.string.premium_unlocked_5,
)

private const val UNSTARTED = Long.MIN_VALUE
private const val MS = 1_000_000L
private const val FINALE_PARTICLES = 8
private const val FINALE_ROCKETS = 6
private val GREETING_DELAY = 700.milliseconds

// Geometry of logo_wide / logo_wide_light (and their holiday variants) in viewport units, after the group's translation
// (-85, -121).
private const val LOGO_WIDTH = 1514f
private const val LOGO_HEIGHT = 481f
private const val EMBLEM_X = 317.9f
private const val EMBLEM_Y = 241.5f
private const val EMBLEM_RADIUS = 225.5f
private const val CHIMNEY_X = 241.5f
private const val CHIMNEY_TOP = 161.4f

// The oranges of the two logo variants.
private val LOGO_ORANGE_ON_DARK = Color(0xFFFB9C1E)
private val LOGO_ORANGE_ON_LIGHT = Color(0xFFD96C00)

// The party colors of the holiday logos (`tools/holiday-logos/generate.py`, PARTY).
private val PARTY_COLORS = listOf(
    Color(0xFFFF5FA2), Color(0xFFFFD23F), Color(0xFF3EC6FF), Color(0xFF6CBF45), Color(0xFFB58CFF),
)
private val WARP_COLOR = Color(0xFF9FE4FF)
