package git.shin.animevsub.ui.theme

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HolidayThemeTest {
  private fun date(year: Int, month: Int, day: Int): Calendar = Calendar.getInstance().apply {
    set(Calendar.YEAR, year)
    set(Calendar.MONTH, month - 1)
    set(Calendar.DAY_OF_MONTH, day)
    set(Calendar.HOUR_OF_DAY, 12)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
  }

  @Test
  fun `new year's day is not Christmas anymore`() {
    val newYear = date(2027, 1, 1)

    assertEquals(HolidayTheme.NEW_YEAR, holidayThemeForDate(newYear))
  }

  @Test
  fun `Christmas ends on December 30`() {
    assertEquals(HolidayTheme.CHRISTMAS, holidayThemeForDate(date(2026, 12, 1)))
    assertEquals(HolidayTheme.CHRISTMAS, holidayThemeForDate(date(2026, 12, 25)))
    assertEquals(HolidayTheme.CHRISTMAS, holidayThemeForDate(date(2026, 12, 30)))
    assertEquals(HolidayTheme.NEW_YEAR, holidayThemeForDate(date(2026, 12, 31)))
  }

  @Test
  fun `new year season covers New Year's Eve through January 2`() {
    assertEquals(HolidayTheme.NEW_YEAR, holidayThemeForDate(date(2026, 12, 31)))
    assertEquals(HolidayTheme.NEW_YEAR, holidayThemeForDate(date(2027, 1, 1)))
    assertEquals(HolidayTheme.NEW_YEAR, holidayThemeForDate(date(2027, 1, 2)))
    assertEquals(HolidayTheme.NONE, holidayThemeForDate(date(2027, 1, 3)))
  }

  @Test
  fun `January 3 to 7 is no longer Christmas`() {
    (3..7).forEach { day ->
      assertEquals(HolidayTheme.NONE, holidayThemeForDate(date(2027, 1, day)))
    }
  }

  @Test
  fun `Vietnamese Lunar New Year 2027 is February 6`() {
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2027, 2, 6)))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2027, 1, 30)))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2027, 2, 13)))
    assertEquals(HolidayTheme.NONE, holidayThemeForDate(date(2027, 1, 29)))
    assertEquals(HolidayTheme.NONE, holidayThemeForDate(date(2027, 2, 14)))
  }

  @Test
  fun `known Tết dates around 2030`() {
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2025, 1, 29)))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2026, 2, 17)))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2028, 1, 26)))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, holidayThemeForDate(date(2030, 2, 2)))
  }

  @Test
  fun `resolve setting supports explicit themes and legacy values`() {
    val july = date(2027, 7, 1)

    assertEquals(HolidayTheme.NONE, resolveHolidayTheme("off", july))
    assertEquals(HolidayTheme.CHRISTMAS, resolveHolidayTheme("on", july))
    assertEquals(HolidayTheme.CHRISTMAS, resolveHolidayTheme("christmas", july))
    assertEquals(HolidayTheme.NEW_YEAR, resolveHolidayTheme("new_year", july))
    assertEquals(HolidayTheme.LUNAR_NEW_YEAR, resolveHolidayTheme("lunar_new_year", july))
    assertEquals(HolidayTheme.NONE, resolveHolidayTheme("auto", july))
    assertEquals(HolidayTheme.NEW_YEAR, resolveHolidayTheme("auto", date(2027, 1, 1)))
  }

  @Test
  fun `new year countdown stops on New Year's Day`() {
    assertEquals(1, daysUntilNewYear(date(2026, 12, 31)))
    assertEquals(0, daysUntilNewYear(date(2027, 1, 1)))
    assertEquals(0, daysUntilNewYear(date(2027, 1, 2)))
    assertEquals(363, daysUntilNewYear(date(2027, 1, 3)))
  }

  @Test
  fun `lunar new year countdown counts down to Tết`() {
    assertEquals(5, daysUntilLunarNewYear(date(2027, 2, 1)))
    assertEquals(0, daysUntilLunarNewYear(date(2027, 2, 6)))
    assertEquals(0, daysUntilLunarNewYear(date(2027, 2, 10)))
    assertTrue(daysUntilLunarNewYear(date(2027, 2, 14)) > 300)
  }
}
