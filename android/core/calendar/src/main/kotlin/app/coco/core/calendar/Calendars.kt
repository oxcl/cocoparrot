package app.coco.core.calendar

// The calendars every Coco app shares (docs/SHARED.md §7); the Kotlin twin of packages/calendar. A date is a CalDate in
// a named Calendar, and calendars convert through the day number (days since 1970-01-01). The fixtures in
// packages/calendar/fixtures are the contract both sides run.

enum class Calendar(val id: String, val displayName: String) {
  Gregorian("gregorian", "Gregorian"),
  Jalali("jalali", "Shamsi");

  companion object {
    fun of(id: String?): Calendar = entries.firstOrNull { it.id == id } ?: Gregorian
  }
}

enum class Lang { En, Fa }

/** A date in some calendar. Months and days start at 1. */
data class CalDate(val y: Int, val m: Int, val d: Int) {
  fun iso(): String = "%04d-%02d-%02d".format(y, m, d)

  companion object {
    fun parseIso(s: String): CalDate? {
      val p = Regex("""^(\d{4})-(\d{2})-(\d{2})$""").matchEntire(s) ?: return null
      return CalDate(p.groupValues[1].toInt(), p.groupValues[2].toInt(), p.groupValues[3].toInt())
    }
  }
}

/** The first occurrence of a yearly date: the date in its own calendar and its day number. */
data class Occurrence(val date: CalDate, val dayNumber: Long)

/** A yearly date as a form holds it: month and day, and the year it began in when known. */
data class YearlyDate(val month: Int, val day: Int, val year: Int?)

object Cal {
  private fun div(a: Long, b: Long) = Math.floorDiv(a, b)
  private fun mod(a: Long, b: Long) = Math.floorMod(a, b)

  private val gregorianDays = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
  private fun gregorianLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

  private fun gregorianToDays(date: CalDate): Long {
    val yy = (if (date.m <= 2) date.y - 1 else date.y).toLong()
    val era = div(yy, 400)
    val yoe = yy - era * 400
    val doy = div(153L * (date.m + (if (date.m > 2) -3 else 9)) + 2, 5) + date.d - 1
    val doe = yoe * 365 + div(yoe, 4) - div(yoe, 100) + doy
    return era * 146097 + doe - 719468
  }

  private fun gregorianFromDays(days: Long): CalDate {
    val z = days + 719468
    val era = div(z, 146097)
    val doe = z - era * 146097
    val yoe = div(doe - div(doe, 1460) + div(doe, 36524) - div(doe, 146096), 365)
    val doy = doe - (365 * yoe + div(yoe, 4) - div(yoe, 100))
    val mp = div(5 * doy + 2, 153)
    val d = (doy - div(153 * mp + 2, 5) + 1).toInt()
    val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
    return CalDate((yoe + era * 400 + (if (m <= 2) 1 else 0)).toInt(), m, d)
  }

  // Jalali: the 33-year arithmetic rule, year y is leap when (25y + 11) mod 33 < 8.
  private fun jalaliLeap(y: Int) = mod(25L * y + 11, 33) < 8

  private fun jalaliLeapsBefore(y: Int): Long {
    val n = (y - 1).toLong()
    var leaps = div(n, 33) * 8
    for (k in 1..mod(n, 33).toInt()) if (jalaliLeap(k)) leaps++
    return leaps
  }

  private fun jalaliYearStart(y: Int): Long = 365L * (y - 1) + jalaliLeapsBefore(y)
  private fun jalaliMonthStart(m: Int): Int = if (m <= 7) 31 * (m - 1) else 186 + 30 * (m - 7)

  /** 11 Dey 1348 is 1970-01-01. */
  private val jalaliEpoch = -(jalaliYearStart(1348) + jalaliMonthStart(10) + 10)

  private fun jalaliToDays(date: CalDate): Long = jalaliEpoch + jalaliYearStart(date.y) + jalaliMonthStart(date.m) + date.d - 1

  private fun jalaliFromDays(days: Long): CalDate {
    val n = days - jalaliEpoch
    var y = (n / 365.24219).toLong().toInt() + 1
    while (jalaliYearStart(y + 1) <= n) y++
    while (jalaliYearStart(y) > n) y--
    val doy = (n - jalaliYearStart(y)).toInt()
    if (doy < 186) return CalDate(y, doy / 31 + 1, doy % 31 + 1)
    val r = doy - 186
    return CalDate(y, 7 + r / 30, r % 30 + 1)
  }

  fun isLeap(cal: Calendar, y: Int): Boolean = if (cal == Calendar.Jalali) jalaliLeap(y) else gregorianLeap(y)

  fun daysInMonth(cal: Calendar, y: Int, m: Int): Int =
    if (cal == Calendar.Jalali) (if (m <= 6) 31 else if (m <= 11) 30 else if (jalaliLeap(y)) 30 else 29)
    else if (m == 2 && gregorianLeap(y)) 29 else gregorianDays[m - 1]

  /** The longest month [m] ever gets (29 February, 30 Esfand). */
  fun maxDaysInMonth(cal: Calendar, m: Int): Int =
    if (cal == Calendar.Jalali) (if (m <= 6) 31 else 30) else if (m == 2) 29 else gregorianDays[m - 1]

  fun validMonthDay(cal: Calendar, m: Int, d: Int) = m in 1..12 && d >= 1 && d <= maxDaysInMonth(cal, m)

  fun toDayNumber(cal: Calendar, date: CalDate): Long = if (cal == Calendar.Jalali) jalaliToDays(date) else gregorianToDays(date)

  fun fromDayNumber(cal: Calendar, days: Long): CalDate = if (cal == Calendar.Jalali) jalaliFromDays(days) else gregorianFromDays(days)

  fun convert(date: CalDate, from: Calendar, to: Calendar): CalDate = if (from == to) date else fromDayNumber(to, toDayNumber(from, date))

  /** The day a yearly month/day falls on in [year]; 29 February or 30 Esfand without it moves to the month's last day. */
  fun occurrenceIn(cal: Calendar, year: Int, m: Int, d: Int) = CalDate(year, m, minOf(d, daysInMonth(cal, year, m)))

  /** The first time a yearly date (month/day of [cal]) comes round on or after [today], a Gregorian date. */
  fun nextOccurrence(cal: Calendar, m: Int, d: Int, today: CalDate): Occurrence {
    val todayN = toDayNumber(Calendar.Gregorian, today)
    val inCal = fromDayNumber(cal, todayN)
    var date = occurrenceIn(cal, inCal.y, m, d)
    var n = toDayNumber(cal, date)
    if (n < todayN) {
      date = occurrenceIn(cal, inCal.y + 1, m, d)
      n = toDayNumber(cal, date)
    }
    return Occurrence(date, n)
  }

  /** The weekday of a day number, Monday = 0 … Sunday = 6 (1970-01-01 was a Thursday). */
  fun weekday(dayNumber: Long): Int = mod(dayNumber + 3, 7).toInt()

  /** Column of the 1st of the month in a week that starts on [weekStart] (Monday = 0 … Sunday = 6). */
  fun firstColumn(cal: Calendar, year: Int, month: Int, weekStart: Int): Int =
    mod(weekday(toDayNumber(cal, CalDate(year, month, 1))) - weekStart.toLong(), 7).toInt()

  /** The week the calendar's own culture starts on: Saturday for Shamsi, Monday for Gregorian. */
  fun weekStart(cal: Calendar): Int = if (cal == Calendar.Jalali) 5 else 0

  /** Whole days from the Gregorian date [from] to [dayNumber]. */
  fun daysUntil(from: CalDate, dayNumber: Long): Long = dayNumber - toDayNumber(Calendar.Gregorian, from)

  /**
   * The same yearly date written in another calendar, for a form whose calendar was switched. With a year (and a real
   * date) the exact day converts; without one the date is the next time it comes round after [today].
   */
  fun reanchor(from: Calendar, to: Calendar, date: YearlyDate, today: CalDate): YearlyDate {
    if (from == to || !validMonthDay(from, date.month, date.day)) return date
    val y = date.year
    if (y != null && date.day <= daysInMonth(from, y, date.month)) {
      val c = convert(CalDate(y, date.month, date.day), from, to)
      return YearlyDate(c.m, c.d, c.y)
    }
    val next = nextOccurrence(from, date.month, date.day, today)
    val c = fromDayNumber(to, next.dayNumber)
    return YearlyDate(c.m, c.d, null)
  }

  private val months: Map<Calendar, Map<Lang, List<String>>> = mapOf(
    Calendar.Gregorian to mapOf(
      Lang.En to listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"),
      Lang.Fa to listOf("ژانویه", "فوریه", "مارس", "آوریل", "مه", "ژوئن", "ژوئیه", "اوت", "سپتامبر", "اکتبر", "نوامبر", "دسامبر"),
    ),
    Calendar.Jalali to mapOf(
      Lang.En to listOf("Farvardin", "Ordibehesht", "Khordad", "Tir", "Mordad", "Shahrivar", "Mehr", "Aban", "Azar", "Dey", "Bahman", "Esfand"),
      Lang.Fa to listOf("فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور", "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند"),
    ),
  )

  fun monthName(cal: Calendar, m: Int, lang: Lang = Lang.En): String = months.getValue(cal).getValue(lang)[m - 1]

  /** "20 December 2026", "29 Azar 1405"; without the year when [year] is false. */
  fun format(cal: Calendar, date: CalDate, lang: Lang = Lang.En, year: Boolean = true): String =
    "${date.d} ${monthName(cal, date.m, lang)}" + if (year) " ${date.y}" else ""
}
