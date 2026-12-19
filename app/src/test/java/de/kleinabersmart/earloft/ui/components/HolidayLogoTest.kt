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
    fun `christmas runs from december 1 to 26`() {
        assertNull(holidayOn(LocalDate.of(2026, 11, 30)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 1)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 24)))
        assertEquals(Holiday.CHRISTMAS, holidayOn(LocalDate.of(2026, 12, 26)))
        assertNull(holidayOn(LocalDate.of(2026, 12, 27)))
        assertNull(holidayOn(LocalDate.of(2027, 1, 1)))
    }

    @Test
    fun `easter runs from maundy thursday to easter monday`() {
        assertNull(holidayOn(LocalDate.of(2026, 4, 1)))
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
}
