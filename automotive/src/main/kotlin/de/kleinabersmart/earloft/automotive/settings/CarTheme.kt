package de.kleinabersmart.earloft.automotive.settings

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.ui.components.LocalIconSize
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.LocalTouchTarget
import de.kleinabersmart.earloft.core.ui.components.ProvideTouchTargets

/** The car's text colors and surfaces, as its own settings and media app draw them (Android Automotive 14). */
private val CarText = Color(0xFFF8F9FA)
private val CarTextSecondary = Color(0xFFAEAFAF)
private val CarHighlight = Color(0xFF182B3D)
private val CarDialog = Color(0xFF1F2124)
private val CarDialogHigh = Color(0xFF2A2D31)
private val CarAccentFallback = Color(0xFF66B5FF)

/** Smallest touch target in the car (design guidelines for custom screens: at least 76 x 76 dp). */
private val CarTouchTarget = 76.dp

/** Icons in rows and Back, in proportion to the 32 sp text (the car's own settings draw theirs at about this size). */
private val CarIconSize = 36.dp

/**
 * The car settings in the car's look instead of the phone's (concept 18.4): black instead of the app's colored surfaces, groups
 * without cards, the car's accent color (the manufacturer's, read from the system theme), text and touch targets at the car's
 * minimum sizes, and pages across the whole screen like the car's own settings. The pages and forms from `:core:ui` stay the
 * phone's; they follow these values.
 */
@Composable
fun CarTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = remember(context) { carColorScheme(systemAccent(context) ?: CarAccentFallback) }
    EarLoftTheme(darkTheme = true) {
        val typography = MaterialTheme.typography
        val carTypography = remember(typography) { typography.forCar() }
        MaterialTheme(colorScheme = colors, typography = carTypography) {
            CompositionLocalProvider(
                // Buttons, switches, radio buttons and Back reserve their space from this, rows and title bars from minTouchSize;
                // ProvideTouchTargets makes taps in that space hit them.
                LocalMinimumInteractiveComponentSize provides CarTouchTarget,
                LocalTouchTarget provides CarTouchTarget,
                LocalPageMaxWidth provides Dp.Infinity,
                LocalIconSize provides CarIconSize,
            ) {
                ProvideTouchTargets(content)
            }
        }
    }
}

/** The accent of the car's system theme (`colorAccent`), which the car's own apps use for switches and progress. */
private fun systemAccent(context: Context): Color? {
    val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent))
    return try {
        if (attrs.hasValue(0)) Color(attrs.getColor(0, 0)) else null
    } finally {
        attrs.recycle()
    }
}

/**
 * Everything the lists lie on is black, so groups show no card, as in the car's lists; dialogs keep a dark gray to stand out. Text
 * on the accent is dark: the light accent with white text would be hard to read on buttons.
 */
private fun carColorScheme(accent: Color): ColorScheme = darkColorScheme(
    primary = accent,
    onPrimary = Color.Black,
    primaryContainer = CarHighlight,
    onPrimaryContainer = CarText,
    secondary = accent,
    onSecondary = Color.Black,
    secondaryContainer = CarHighlight,
    onSecondaryContainer = CarText,
    tertiary = accent,
    onTertiary = Color.Black,
    tertiaryContainer = CarHighlight,
    onTertiaryContainer = CarText,
    background = Color.Black,
    onBackground = CarText,
    surface = Color.Black,
    onSurface = CarText,
    surfaceVariant = CarDialog,
    onSurfaceVariant = CarTextSecondary,
    surfaceTint = Color.Black,
    surfaceBright = CarDialogHigh,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color.Black,
    surfaceContainer = Color.Black,
    surfaceContainerHigh = CarDialog,
    surfaceContainerHighest = CarDialogHigh,
    inverseSurface = CarText,
    inverseOnSurface = Color.Black,
    outline = Color(0xFF6F7275),
    outlineVariant = Color(0xFF2E3134),
)

/**
 * The car's text sizes (design guidelines for custom screens: primary text at least 32 dp, secondary at least 24 dp; the car's
 * own settings use the same). List titles, fields and page titles are primary; summaries, hints, section headers and labels
 * secondary. Without the phone's letter spacing: the car's text is set tight.
 */
private fun Typography.forCar(): Typography = copy(
    headlineSmall = headlineSmall.sized(36, 44),
    titleLarge = titleLarge.sized(32, 40),
    titleMedium = titleMedium.sized(24, 32),
    titleSmall = titleSmall.sized(24, 32),
    bodyLarge = bodyLarge.sized(32, 40),
    bodyMedium = bodyMedium.sized(24, 32),
    bodySmall = bodySmall.sized(24, 32),
    labelLarge = labelLarge.sized(28, 36),
    labelMedium = labelMedium.sized(24, 32),
    labelSmall = labelSmall.sized(24, 32),
)

private fun TextStyle.sized(size: Int, lineHeight: Int): TextStyle =
    copy(fontSize = size.sp, lineHeight = lineHeight.sp, letterSpacing = 0.sp)
