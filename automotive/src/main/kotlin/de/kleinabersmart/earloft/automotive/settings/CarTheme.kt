package de.kleinabersmart.earloft.automotive.settings

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme

/** The car's text colors and surfaces, as its own settings and media app draw them (Android Automotive 14). */
private val CarText = Color(0xFFF8F9FA)
private val CarTextSecondary = Color(0xFFAEAFAF)
private val CarHighlight = Color(0xFF182B3D)
private val CarDialog = Color(0xFF1F2124)
private val CarDialogHigh = Color(0xFF2A2D31)
private val CarAccentFallback = Color(0xFF66B5FF)

/**
 * The car settings in the car's look instead of the phone's (concept 18.4): black instead of the app's colored surfaces, groups
 * without cards, the car's accent color (the manufacturer's, read from the system theme), and text as large as in the car's own
 * settings. The pages and forms from `:core:ui` stay the phone's; only colors and type change.
 */
@Composable
fun CarTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = remember(context) { carColorScheme(systemAccent(context) ?: CarAccentFallback) }
    EarLoftTheme(darkTheme = true) {
        val typography = MaterialTheme.typography
        val carTypography = remember(typography) { typography.forCar() }
        MaterialTheme(colorScheme = colors, typography = carTypography, content = content)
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
 * Sizes of the car's settings (measured on Automotive 14): list titles about 1.45 times the phone's, summaries and section
 * headers 1.2 times, page titles about the same.
 */
private fun Typography.forCar(): Typography = copy(
    titleLarge = titleLarge.scaled(1.05f),
    titleMedium = titleMedium.scaled(1.2f),
    titleSmall = titleSmall.scaled(1.2f),
    bodyLarge = bodyLarge.scaled(1.45f),
    bodyMedium = bodyMedium.scaled(1.2f),
    bodySmall = bodySmall.scaled(1.2f),
    labelLarge = labelLarge.scaled(1.3f),
    labelMedium = labelMedium.scaled(1.2f),
    labelSmall = labelSmall.scaled(1.2f),
)

/** Larger, and without the phone's letter spacing: the car's text is set tight. */
private fun TextStyle.scaled(factor: Float): TextStyle =
    copy(fontSize = fontSize * factor, lineHeight = lineHeight * factor, letterSpacing = 0.sp)
