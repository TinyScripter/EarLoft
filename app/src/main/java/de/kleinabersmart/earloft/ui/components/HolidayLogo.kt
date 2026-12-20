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
 * Holidays and special days on which the logo dresses up (`tools/holiday-logos/generate.py`). The emblem keeps its
 * geometry, so the effects of [PlayfulAppLogo] fit every variant. [logoDark] and [logoLight] are null for days that
 * only change the tap animation.
 */
enum class Holiday(
    @param:DrawableRes val logoDark: Int?,
    @param:DrawableRes val logoLight: Int?,
    /** Rises from the chimney instead of the note when the logo is tapped. */
    @param:DrawableRes val particle: Int,
    /** The particles get the party colors instead of the logo's orange. */
    val colorful: Boolean = false,
) {
    NEW_YEAR(R.drawable.logo_wide_new_year, R.drawable.logo_wide_new_year_light, R.drawable.ic_logo_star),
    VALENTINE(R.drawable.logo_wide_valentine, R.drawable.logo_wide_valentine_light, R.drawable.ic_logo_heart),
    CARNIVAL(
        R.drawable.logo_wide_carnival, R.drawable.logo_wide_carnival_light, R.drawable.ic_logo_confetti, colorful = true,
    ),
    EASTER(R.drawable.logo_wide_easter, R.drawable.logo_wide_easter_light, R.drawable.ic_logo_egg),

    /** No logo of its own: the tap animation goes wrong on purpose. */
    APRIL_FOOLS(null, null, DesignR.drawable.ic_music_note),
    SPACE_DAY(R.drawable.logo_wide_space_day, R.drawable.logo_wide_space_day_light, R.drawable.ic_logo_star),
    MUSIC_DAY(
        R.drawable.logo_wide_music_day, R.drawable.logo_wide_music_day_light, DesignR.drawable.ic_music_note,
        colorful = true,
    ),
    HALLOWEEN(R.drawable.logo_wide_halloween, R.drawable.logo_wide_halloween_light, R.drawable.ic_logo_bat),
    BIRTHDAY(
        R.drawable.logo_wide_birthday, R.drawable.logo_wide_birthday_light, R.drawable.ic_logo_balloon, colorful = true,
    ),
    CHRISTMAS(R.drawable.logo_wide_christmas, R.drawable.logo_wide_christmas_light, R.drawable.ic_logo_snowflake),
}

/** The holiday of today, or null on ordinary days and with the setting off. Provided by `MainActivity`. */
val LocalHoliday = staticCompositionLocalOf<Holiday?> { null }

/** Today's holiday if [enabled]; checked again whenever the app comes back to the foreground, e.g. on the next day. */
@Composable
fun rememberHoliday(enabled: Boolean): Holiday? {
    val today = rememberToday()
    return if (enabled) remember(today) { holidayOn(today) } else null
}

/** Today, refreshed whenever the app comes back to the foreground. */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        today = LocalDate.now()
        onPauseOrDispose { }
    }
    return today
}

/**
 * Lets the logo greet the user with its holiday animation once per day. Provided by `MainActivity`; the default never
 * greets (previews, tests).
 */
fun interface HolidayGreeting {
    /** True exactly once for [day], for the first logo that asks; persisted across app starts. */
    suspend fun claim(day: LocalDate): Boolean
}

val LocalHolidayGreeting = staticCompositionLocalOf { HolidayGreeting { false } }

@DrawableRes
fun logoRes(holiday: Holiday?, dark: Boolean): Int =
    (if (dark) holiday?.logoDark else holiday?.logoLight) ?: if (dark) R.drawable.logo_wide else R.drawable.logo_wide_light

@DrawableRes
fun logoParticleRes(holiday: Holiday?): Int = holiday?.particle ?: DesignR.drawable.ic_music_note

/** The day EarLoft was first published (GitHub release `v0.1.0-beta.1`). */
val FIRST_RELEASE: LocalDate = LocalDate.of(2026, 11, 17)

/** How many years ago EarLoft was first published, counted by calendar year: during the birthday days, its age. */
fun appAgeYears(date: LocalDate): Int = date.year - FIRST_RELEASE.year

/**
 * The holiday whose logo is shown on [date]:
 * - New Year on December 31 and January 1,
 * - Valentine's Day on February 14 (also during carnival),
 * - carnival from the Thursday before Shrove Monday to Shrove Tuesday,
 * - Easter from Maundy Thursday to Easter Monday,
 * - April Fools' Day on April 1 unless it falls on Easter (it has no logo of its own),
 * - the space day on May 4,
 * - the music day (Fête de la Musique) on June 21,
 * - Halloween from October 24 to 31,
 * - the app's birthday from two days before to two days after [FIRST_RELEASE], from the first anniversary on,
 * - Christmas from December 1 to 30.
 */
fun holidayOn(date: LocalDate): Holiday? {
    val easter = easterSunday(date.year)
    val birthday = FIRST_RELEASE.withYear(date.year)
    return when {
        date.month == Month.DECEMBER && date.dayOfMonth == 31 || date.month == Month.JANUARY && date.dayOfMonth == 1 ->
            Holiday.NEW_YEAR
        date.month == Month.DECEMBER -> Holiday.CHRISTMAS
        date.month == Month.FEBRUARY && date.dayOfMonth == 14 -> Holiday.VALENTINE
        date.isWithin(easter.minusDays(52), easter.minusDays(47)) -> Holiday.CARNIVAL
        date.isWithin(easter.minusDays(3), easter.plusDays(1)) -> Holiday.EASTER
        date.month == Month.APRIL && date.dayOfMonth == 1 -> Holiday.APRIL_FOOLS
        date.month == Month.MAY && date.dayOfMonth == 4 -> Holiday.SPACE_DAY
        date.month == Month.JUNE && date.dayOfMonth == 21 -> Holiday.MUSIC_DAY
        date.month == Month.OCTOBER && date.dayOfMonth >= 24 -> Holiday.HALLOWEEN
        appAgeYears(date) >= 1 && date.isWithin(birthday.minusDays(2), birthday.plusDays(2)) -> Holiday.BIRTHDAY
        else -> null
    }
}

private fun LocalDate.isWithin(first: LocalDate, last: LocalDate) = !isBefore(first) && !isAfter(last)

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
