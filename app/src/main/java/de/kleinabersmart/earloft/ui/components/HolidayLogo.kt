package de.kleinabersmart.earloft.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.kleinabersmart.earloft.R
import java.time.LocalDate
import java.time.Month
import de.kleinabersmart.earloft.core.designsystem.R as DesignR

/**
 * Holidays on which the logo dresses up (`tools/holiday-logos/generate.py`). The emblem keeps its geometry, so the
 * effects of [PlayfulAppLogo] fit every variant.
 */
enum class Holiday(
    @param:DrawableRes val logoDark: Int,
    @param:DrawableRes val logoLight: Int,
    /** Rises from the chimney instead of the note when the logo is tapped. */
    @param:DrawableRes val particle: Int,
) {
    CHRISTMAS(R.drawable.logo_wide_christmas, R.drawable.logo_wide_christmas_light, R.drawable.ic_logo_snowflake),
    EASTER(R.drawable.logo_wide_easter, R.drawable.logo_wide_easter_light, R.drawable.ic_logo_egg),
    HALLOWEEN(R.drawable.logo_wide_halloween, R.drawable.logo_wide_halloween_light, R.drawable.ic_logo_bat),
}

/** The holiday of today, or null on ordinary days and with the setting off. Provided by `MainActivity`. */
val LocalHoliday = staticCompositionLocalOf<Holiday?> { null }

/** Today's holiday if [enabled]; checked again whenever the app comes back to the foreground, e.g. on the next day. */
@Composable
fun rememberHoliday(enabled: Boolean): Holiday? {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        today = LocalDate.now()
        onPauseOrDispose { }
    }
    return if (enabled) remember(today) { holidayOn(today) } else null
}

@DrawableRes
fun logoRes(holiday: Holiday?, dark: Boolean): Int = when {
    holiday == null -> if (dark) R.drawable.logo_wide else R.drawable.logo_wide_light
    dark -> holiday.logoDark
    else -> holiday.logoLight
}

@DrawableRes
fun logoParticleRes(holiday: Holiday?): Int = holiday?.particle ?: DesignR.drawable.ic_music_note

/**
 * The holiday whose logo is shown on [date]: Christmas from December 1 to 26, Easter from Maundy Thursday to Easter
 * Monday, Halloween from October 24 to 31.
 */
fun holidayOn(date: LocalDate): Holiday? {
    val easter = easterSunday(date.year)
    return when {
        date.month == Month.DECEMBER && date.dayOfMonth <= 26 -> Holiday.CHRISTMAS
        date.month == Month.OCTOBER && date.dayOfMonth >= 24 -> Holiday.HALLOWEEN
        !date.isBefore(easter.minusDays(3)) && !date.isAfter(easter.plusDays(1)) -> Holiday.EASTER
        else -> null
    }
}

/** Easter Sunday in the Gregorian calendar (anonymous Gregorian algorithm, "Meeus/Jones/Butcher"). */
internal fun easterSunday(year: Int): LocalDate {
    val a = year % 19
    val b = year / 100
    val c = year % 100
    val d = b / 4
    val e = b % 4
    val f = (b + 8) / 25
    val g = (b - f + 1) / 3
    val h = (19 * a + b - d - g + 15) % 30
    val i = c / 4
    val k = c % 4
    val l = (32 + 2 * e + 2 * i - h - k) % 7
    val m = (a + 11 * h + 22 * l) / 451
    val month = (h + l - 7 * m + 114) / 31
    val day = (h + l - 7 * m + 114) % 31 + 1
    return LocalDate.of(year, month, day)
}
