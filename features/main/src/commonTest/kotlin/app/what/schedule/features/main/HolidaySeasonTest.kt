package app.what.schedule.features.main

import app.what.schedule.data.local.settings.isHolidaySeason
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HolidaySeasonTest {

    @Test
    fun `holiday season runs inclusively from December 1 through January 10`() {
        assertFalse(isHolidaySeason(LocalDate(2026, 11, 30)))
        assertTrue(isHolidaySeason(LocalDate(2026, 12, 1)))
        assertTrue(isHolidaySeason(LocalDate(2026, 12, 15)))
        assertTrue(isHolidaySeason(LocalDate(2026, 12, 31)))
        assertTrue(isHolidaySeason(LocalDate(2027, 1, 1)))
        assertTrue(isHolidaySeason(LocalDate(2027, 1, 10)))
        assertFalse(isHolidaySeason(LocalDate(2027, 1, 11)))
        assertFalse(isHolidaySeason(LocalDate(2026, 6, 15)))
    }
}
