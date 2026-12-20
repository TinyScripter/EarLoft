package de.kleinabersmart.earloft.ui.components

import de.kleinabersmart.earloft.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class HolidayLogoTest {

    @Test
    fun `easter sunday matches the calendar, including the earliest and latest possible dates`() {
        assertEquals(LocalDate.of(2000, 4, 23), easterSunday(2000))
        assertEquals(LocalDate.of(2019, 4, 21), easterSunday(2019))
        assertEquals(LocalDate.of(2024, 3, 31), easterSunday(2024))
        assertEquals(LocalDate.of(2025, 4, 20), easterSunday(2025))
        assertEquals(LocalDate.of(2026, 4, 5), easterSunday(2026))
        assertEquals(LocalDate.of(2027, 3, 28), easterSunday(2027))
        assertEquals(LocalDate.of(2038, 4, 25), easterSunday(2038))
        assertEquals(LocalDate.of(2285, 3, 22), easterSunday(2285))
    }

    @Test
    fun `christmas runs from december 1 to 30, then new year until january 1`() {
        assertNull(holidayOn(LocalDate.of(2026, 11, 30)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 1)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 24)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 30)))
        assertEquals(Holiday.NEW_YEAR, holidayOn(LocalDate.of(2026, 12, 31)))
        assertEquals(Holiday.NEW_YEAR, holidayOn(LocalDate.of(2027, 1, 1)))
        assertNull(holidayOn(LocalDate.of(2027, 1, 2)))
    }

    @Test
    fun `carnival runs from the thursday before shrove monday to shrove tuesday, valentine wins on february 14`() {
        // 2027: Easter on March 28, Shrove Monday on February 8.
        assertNull(holidayOn(LocalDate.of(2027, 2, 3)))
        assertEquals(Holiday.CARNIVAL, holidayOn(LocalDate.of(2027, 2, 4)))
        assertEquals(Holiday.CARNIVAL, holidayOn(LocalDate.of(2027, 2, 9)))
        assertNull(holidayOn(LocalDate.of(2027, 2, 10)))
        assertEquals(Holiday.VALENTINE, holidayOn(LocalDate.of(2027, 2, 14)))
        // 2026: Shrove Monday on February 16, so February 14 lies within carnival.
        assertEquals(Holiday.CARNIVAL, holidayOn(LocalDate.of(2026, 2, 13)))
        assertEquals(Holiday.VALENTINE, holidayOn(LocalDate.of(2026, 2, 14)))
        assertEquals(Holiday.CARNIVAL, holidayOn(LocalDate.of(2026, 2, 15)))
    }

    @Test
    fun `single days`() {
        assertEquals(Holiday.APRIL_FOOLS, holidayOn(LocalDate.of(2027, 4, 1)))
        assertNull(holidayOn(LocalDate.of(2027, 4, 2)))
        assertEquals(Holiday.SPACE_DAY, holidayOn(LocalDate.of(2027, 5, 4)))
        assertNull(holidayOn(LocalDate.of(2027, 5, 5)))
        assertEquals(Holiday.MUSIC_DAY, holidayOn(LocalDate.of(2027, 6, 21)))
        assertNull(holidayOn(LocalDate.of(2027, 6, 22)))
    }

    @Test
    fun `easter keeps its logo when april 1 falls within it`() {
        // 2029: Easter Sunday on April 1.
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2029, 4, 1)))
    }

    @Test
    fun `birthday runs two days around the first release, from the first anniversary on`() {
        assertNull(holidayOn(LocalDate.of(2026, 11, 17)))
        assertNull(holidayOn(LocalDate.of(2027, 11, 14)))
        assertEquals(Holiday.BIRTHDAY, holidayOn(LocalDate.of(2027, 11, 15)))
        assertEquals(Holiday.BIRTHDAY, holidayOn(LocalDate.of(2027, 11, 17)))
        assertEquals(Holiday.BIRTHDAY, holidayOn(LocalDate.of(2027, 11, 19)))
        assertNull(holidayOn(LocalDate.of(2027, 11, 20)))
        assertEquals(1, appAgeYears(LocalDate.of(2027, 11, 15)))
        assertEquals(3, appAgeYears(LocalDate.of(2029, 11, 19)))
    }

    @Test
    fun `easter runs from maundy thursday to easter monday`() {
        assertNull(holidayOn(LocalDate.of(2026, 3, 31)))
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2026, 4, 2)))
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2026, 4, 5)))
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2026, 4, 6)))
        assertNull(holidayOn(LocalDate.of(2026, 4, 7)))
        // across the turn of the month
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2024, 3, 28)))
        assertEquals(Holiday.EASTER, holidayOn(LocalDate.of(2024, 4, 1)))
    }

    @Test
    fun `halloween runs from october 24 to 31`() {
        assertNull(holidayOn(LocalDate.of(2026, 10, 23)))
        assertEquals(Holiday.HALLOWEEN, holidayOn(LocalDate.of(2026, 10, 24)))
        assertEquals(Holiday.HALLOWEEN, holidayOn(LocalDate.of(2026, 10, 31)))
        assertNull(holidayOn(LocalDate.of(2026, 11, 1)))
    }

    @Test
    fun `ordinary days show the normal logo`() {
        assertNull(holidayOn(LocalDate.of(2026, 7, 15)))
        assertEquals(R.drawable.logo_wide, logoRes(null, dark = true))
        assertEquals(R.drawable.logo_wide_light, logoRes(null, dark = false))
        assertEquals(R.drawable.logo_wide_easter_light, logoRes(Holiday.EASTER, dark = false))
    }

    @Test
    fun `april fools has no logo of its own`() {
        assertEquals(R.drawable.logo_wide, logoRes(Holiday.APRIL_FOOLS, dark = true))
        assertEquals(R.drawable.logo_wide_light, logoRes(Holiday.APRIL_FOOLS, dark = false))
    }

    @Test
    fun `every day of a year gets at most one holiday and every holiday occurs`() {
        val seen = (0 until 365).mapNotNull { holidayOn(LocalDate.of(2027, 1, 1).plusDays(it.toLong())) }.toSet()
        assertEquals(Holiday.entries.toSet(), seen)
    }
}
