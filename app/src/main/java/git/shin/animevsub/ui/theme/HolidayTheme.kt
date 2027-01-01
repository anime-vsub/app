package git.shin.animevsub.ui.theme

import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.ChronoUnit
import java.util.Calendar

/** Seasonal app theme selected automatically or from Settings. */
enum class HolidayTheme {
  NONE,
  CHRISTMAS,
  NEW_YEAR,
  LUNAR_NEW_YEAR
}

/** Days before and after Lunar New Year's Day that keep the Tết theme up. */
private const val LUNAR_NEW_YEAR_RADIUS_DAYS = 7L

/**
 * Vietnamese Tết (mùng 1 Tết Nguyên Đán) dates, in Vietnam's UTC+7 calendar.
 * The table follows the astronomical Vietnamese calendar, which can differ
 * from the Chinese calendar by a day around midnight (e.g. 2030).
 */
private val lunarNewYearDates: Map<Int, MonthDay> = mapOf(
  2024 to MonthDay.of(2, 10),
  2025 to MonthDay.of(1, 29),
  2026 to MonthDay.of(2, 17),
  2027 to MonthDay.of(2, 6),
  2028 to MonthDay.of(1, 26),
  2029 to MonthDay.of(2, 13),
  2030 to MonthDay.of(2, 2),
  2031 to MonthDay.of(1, 23),
  2032 to MonthDay.of(2, 11),
  2033 to MonthDay.of(1, 31),
  2034 to MonthDay.of(2, 19),
  2035 to MonthDay.of(2, 8),
  2036 to MonthDay.of(1, 28),
  2037 to MonthDay.of(2, 15),
  2038 to MonthDay.of(2, 4),
  2039 to MonthDay.of(1, 24),
  2040 to MonthDay.of(2, 12),
  2041 to MonthDay.of(2, 1),
  2042 to MonthDay.of(1, 22),
  2043 to MonthDay.of(2, 10),
  2044 to MonthDay.of(1, 30),
  2045 to MonthDay.of(2, 17),
  2046 to MonthDay.of(2, 6),
  2047 to MonthDay.of(1, 26),
  2048 to MonthDay.of(2, 14),
  2049 to MonthDay.of(2, 2),
  2050 to MonthDay.of(1, 23),
  2051 to MonthDay.of(2, 11),
  2052 to MonthDay.of(2, 1),
  2053 to MonthDay.of(2, 18),
  2054 to MonthDay.of(2, 8),
  2055 to MonthDay.of(1, 28),
  2056 to MonthDay.of(2, 15),
  2057 to MonthDay.of(2, 4),
  2058 to MonthDay.of(1, 24),
  2059 to MonthDay.of(2, 12),
  2060 to MonthDay.of(2, 2),
  2061 to MonthDay.of(1, 21),
  2062 to MonthDay.of(2, 9),
  2063 to MonthDay.of(1, 29),
  2064 to MonthDay.of(2, 17),
  2065 to MonthDay.of(2, 5),
  2066 to MonthDay.of(1, 26),
  2067 to MonthDay.of(2, 14),
  2068 to MonthDay.of(2, 3),
  2069 to MonthDay.of(1, 23),
  2070 to MonthDay.of(2, 11),
  2071 to MonthDay.of(2, 1),
  2072 to MonthDay.of(2, 19),
  2073 to MonthDay.of(2, 7),
  2074 to MonthDay.of(1, 27),
  2075 to MonthDay.of(2, 15),
  2076 to MonthDay.of(2, 5),
  2077 to MonthDay.of(1, 24),
  2078 to MonthDay.of(2, 12),
  2079 to MonthDay.of(2, 2),
  2080 to MonthDay.of(1, 22),
  2081 to MonthDay.of(2, 9),
  2082 to MonthDay.of(1, 29),
  2083 to MonthDay.of(2, 17),
  2084 to MonthDay.of(2, 6),
  2085 to MonthDay.of(1, 26),
  2086 to MonthDay.of(2, 14),
  2087 to MonthDay.of(2, 3),
  2088 to MonthDay.of(1, 24),
  2089 to MonthDay.of(2, 10),
  2090 to MonthDay.of(1, 30),
  2091 to MonthDay.of(2, 18),
  2092 to MonthDay.of(2, 7),
  2093 to MonthDay.of(1, 27),
  2094 to MonthDay.of(2, 15),
  2095 to MonthDay.of(2, 5),
  2096 to MonthDay.of(1, 25),
  2097 to MonthDay.of(2, 12),
  2098 to MonthDay.of(2, 1),
  2099 to MonthDay.of(1, 21),
  2100 to MonthDay.of(2, 9)
)

fun lunarNewYearDate(year: Int): MonthDay? = lunarNewYearDates[year]

/** December 1–30. December 31 switches to the New Year theme. */
fun isChristmasSeason(date: Calendar = Calendar.getInstance()): Boolean {
  val month = date.get(Calendar.MONTH)
  val day = date.get(Calendar.DAY_OF_MONTH)
  return month == Calendar.DECEMBER && day <= 30
}

/** New Year's Eve and the first two days of the new year. */
fun isNewYearSeason(date: Calendar = Calendar.getInstance()): Boolean {
  val month = date.get(Calendar.MONTH)
  val day = date.get(Calendar.DAY_OF_MONTH)
  return (month == Calendar.DECEMBER && day == 31) ||
    (month == Calendar.JANUARY && day <= 2)
}

/** Seven days before through seven days after Vietnamese Lunar New Year. */
fun isLunarNewYearSeason(date: Calendar = Calendar.getInstance()): Boolean {
  val year = date.get(Calendar.YEAR)
  val tet = lunarNewYearDates[year] ?: return false
  val today = date.toLocalDate()
  val tetDay = LocalDate.of(year, tet.monthValue, tet.dayOfMonth)
  val diff = ChronoUnit.DAYS.between(today, tetDay)
  return diff in -LUNAR_NEW_YEAR_RADIUS_DAYS..LUNAR_NEW_YEAR_RADIUS_DAYS
}

/** Resolves the theme shown in automatic mode for the given date. */
fun holidayThemeForDate(date: Calendar = Calendar.getInstance()): HolidayTheme = when {
  isLunarNewYearSeason(date) -> HolidayTheme.LUNAR_NEW_YEAR
  isNewYearSeason(date) -> HolidayTheme.NEW_YEAR
  isChristmasSeason(date) -> HolidayTheme.CHRISTMAS
  else -> HolidayTheme.NONE
}

/**
 * Resolves the stored preference value into a concrete theme.
 * "on" is the legacy value for the Christmas setting and is kept as an alias.
 */
fun resolveHolidayTheme(
  setting: String,
  date: Calendar = Calendar.getInstance()
): HolidayTheme = when (setting) {
  "off", "none" -> HolidayTheme.NONE
  "on", "christmas" -> HolidayTheme.CHRISTMAS
  "new_year" -> HolidayTheme.NEW_YEAR
  "lunar_new_year", "lunar" -> HolidayTheme.LUNAR_NEW_YEAR
  else -> holidayThemeForDate(date)
}

/** Days until January 1; 0 while New Year's Day (and January 2) is being celebrated. */
fun daysUntilNewYear(date: Calendar = Calendar.getInstance()): Int {
  val today = date.toLocalDate()
  if (today.monthValue == 1 && today.dayOfMonth <= 2) return 0
  val targetYear = if (today.monthValue == 12) today.year + 1 else today.year
  val target = LocalDate.of(targetYear, 1, 1)
  val days = ChronoUnit.DAYS.between(today, target).toInt()
  return if (days >= 0) {
    days
  } else {
    ChronoUnit.DAYS.between(today, LocalDate.of(targetYear + 1, 1, 1)).toInt()
  }
}

/** Days until Vietnamese Lunar New Year; 0 on and during the first week of Tết. */
fun daysUntilLunarNewYear(date: Calendar = Calendar.getInstance()): Int {
  val today = date.toLocalDate()
  val year = today.year
  lunarNewYearDates[year]?.let { tet ->
    val tetDay = LocalDate.of(year, tet.monthValue, tet.dayOfMonth)
    val diff = ChronoUnit.DAYS.between(today, tetDay).toInt()
    if (diff >= -LUNAR_NEW_YEAR_RADIUS_DAYS) return diff.coerceAtLeast(0)
  }
  val nextTet = lunarNewYearDates[year + 1] ?: return 0
  val nextTetDay = LocalDate.of(year + 1, nextTet.monthValue, nextTet.dayOfMonth)
  return ChronoUnit.DAYS.between(today, nextTetDay).toInt().coerceAtLeast(0)
}

private fun Calendar.toLocalDate(): LocalDate = LocalDate.of(
  get(Calendar.YEAR),
  get(Calendar.MONTH) + 1,
  get(Calendar.DAY_OF_MONTH)
)
