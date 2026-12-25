package app.coco.core.calendar

// Repeating events (docs/calendar/API.md "Repeating"): RFC 5545 rules, and RFC 7529's RSCALE=PERSIAN for rules counted in
// Shamsi months and years. A rule works on local dates only, as day numbers; Zones.kt and Occurrences.kt add the time.
// Twin of packages/calendar recurrence.ts; packages/calendar/fixtures/recurrence.json is the contract both run.

enum class Freq { DAILY, WEEKLY, MONTHLY, YEARLY }

/** What happens to a day a month doesn't have: left out, or the month's last day. */
enum class Skip { Omit, Backward }

/** A weekday (Monday = 0 … Sunday = 6); [n] is which one in the month or year (-1 = the last), 0 = every one. */
data class RuleDay(val day: Int, val n: Int = 0)

data class Rule(
  val freq: Freq,
  val interval: Int = 1,
  val count: Int? = null,
  /** The last date or local time: "YYYY-MM-DD", "YYYY-MM-DDTHH:MM", or the same with "Z" when the rule had it in UTC (see [Recurrence.local]). */
  val until: String? = null,
  val byDay: List<RuleDay> = emptyList(),
  val byMonthDay: List<Int> = emptyList(),
  /** Months of [calendar]. */
  val byMonth: List<Int> = emptyList(),
  val bySetPos: List<Int> = emptyList(),
  /** The day weeks start on, Monday = 0. */
  val wkst: Int = 0,
  /** The calendar whose months and years the rule counts. */
  val calendar: Calendar = Calendar.Gregorian,
  val skip: Skip = Skip.Omit,
)

/** A usual way to repeat an event; [rrule] is for the event, [text] for the list. */
data class RulePreset(val id: String, val rrule: String, val text: String)

object Recurrence {
  private val dayCodes = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
  private const val MAX_TEXT = 2000

  // ---------- Text <-> rule ----------

  /** An `rrule` text (with or without "RRULE:"), or null when it is wrong or uses something unsupported. */
  fun parse(text: String): Rule? = runCatching { read(text) }.getOrNull()

  /** Why [parse] gives null ("BYHOUR is not supported"); null for a rule that works. */
  fun problem(text: String): String? = try {
    read(text)
    null
  } catch (e: BadRule) {
    e.message
  }

  private class BadRule(message: String) : Exception(message)

  private val number = Regex("[+-]?[0-9]{1,3}")
  private val positive = Regex("[0-9]{1,6}")
  private val ruleDay = Regex("([+-]?[0-9]{1,2})?(MO|TU|WE|TH|FR|SA|SU)")
  private val untilForm = Regex("([0-9]{4})([0-9]{2})([0-9]{2})(?:T([0-9]{2})([0-9]{2})[0-9]{2}(Z?))?")

  /** Whole numbers from ±1 to ±max, sorted and without doubles; null when one isn't. */
  private fun numbers(value: String, max: Int, negative: Boolean): List<Int>? = value.split(",").map { part ->
    if (!number.matches(part)) return null
    val n = part.toInt()
    if (n == 0 || n > max || n < -max || (n < 0 && !negative)) return null
    n
  }.distinct().sorted()

  private fun ruleDays(value: String): List<RuleDay>? = value.split(",").map { part ->
    val m = ruleDay.matchEntire(part) ?: return null
    val n = m.groupValues[1].ifEmpty { null }?.toInt()
    if (n != null && (n == 0 || n > 53 || n < -53)) return null
    RuleDay(dayCodes.indexOf(m.groupValues[2]), n ?: 0)
  }.distinct().sortedWith(compareBy({ it.n }, { it.day }))

  private fun untilText(value: String): String? {
    val g = (untilForm.matchEntire(value) ?: return null).groupValues
    val (y, m, d) = Triple(g[1].toInt(), g[2].toInt(), g[3].toInt())
    if (m !in 1..12 || d < 1 || d > Cal.daysInMonth(Calendar.Gregorian, y, m)) return null
    val date = "${g[1]}-${g[2]}-${g[3]}"
    if (g[4].isEmpty()) return date
    // Seconds are dropped: events start on whole minutes, so 09:59:59 and 09:59 let the same ones through.
    return if (g[4].toInt() > 23 || g[5].toInt() > 59) null else "${date}T${g[4]}:${g[5]}${g[6]}"
  }

  private fun read(text: String): Rule {
    if (text.length > MAX_TEXT) throw BadRule("it is too long")
    val parts = LinkedHashMap<String, String>()
    for (part in text.trim().uppercase(java.util.Locale.ROOT).removePrefix("RRULE:").split(";")) {
      if (part.isEmpty()) continue
      val eq = part.indexOf('=')
      if (eq < 1 || part.substring(0, eq) in parts) throw BadRule("\"${part.take(40)}\" can't be read")
      parts[part.substring(0, eq)] = part.substring(eq + 1)
    }
    val freqText = parts["FREQ"].orEmpty().ifEmpty { throw BadRule("it has no FREQ") }
    val freq = Freq.entries.firstOrNull { it.name == freqText } ?: throw BadRule("FREQ=${freqText.take(20)} is not supported")
    var rule = Rule(freq)
    for ((name, value) in parts) {
      val next: Rule? = when (name) {
        "FREQ" -> rule
        "INTERVAL" -> value.takeIf(positive::matches)?.toInt()?.takeIf { it > 0 }?.let { rule.copy(interval = it) }
        "COUNT" -> value.takeIf(positive::matches)?.toInt()?.takeIf { it > 0 }?.let { rule.copy(count = it) }
        "UNTIL" -> untilText(value)?.let { rule.copy(until = it) }
        "BYDAY" -> ruleDays(value)?.let { rule.copy(byDay = it) }
        "BYMONTHDAY" -> numbers(value, 31, true)?.let { rule.copy(byMonthDay = it) }
        "BYMONTH" -> numbers(value, 12, false)?.let { rule.copy(byMonth = it) }
        "BYSETPOS" -> numbers(value, 366, true)?.let { rule.copy(bySetPos = it) }
        "WKST" -> dayCodes.indexOf(value).takeIf { it >= 0 }?.let { rule.copy(wkst = it) }
        "RSCALE" -> when (value) {
          "PERSIAN" -> rule.copy(calendar = Calendar.Jalali)
          "GREGORIAN" -> rule
          else -> null
        }
        "SKIP" -> when (value) {
          "BACKWARD" -> rule.copy(skip = Skip.Backward)
          "OMIT" -> rule
          else -> null
        }
        else -> throw BadRule("${name.take(20)} is not supported")
      }
      rule = next ?: throw BadRule("$name=${value.take(40)} is not supported")
    }
    if (rule.count != null && rule.until != null) throw BadRule("it has both COUNT and UNTIL")
    if (freq == Freq.WEEKLY && rule.byMonthDay.isNotEmpty()) throw BadRule("BYMONTHDAY can't be used in a weekly rule")
    if ((freq == Freq.WEEKLY || freq == Freq.DAILY) && rule.byDay.any { it.n != 0 }) throw BadRule("BYDAY can't count weekdays in a daily or weekly rule")
    return rule
  }

  /** The rule as text, without "RRULE:". Always the same for the same rule; RFC 7529 allows SKIP only next to RSCALE. */
  fun format(rule: Rule): String = buildList {
    if (rule.calendar == Calendar.Jalali) add("RSCALE=PERSIAN") else if (rule.skip == Skip.Backward) add("RSCALE=GREGORIAN")
    add("FREQ=${rule.freq.name}")
    if (rule.skip == Skip.Backward) add("SKIP=BACKWARD")
    if (rule.interval != 1) add("INTERVAL=${rule.interval}")
    rule.count?.let { add("COUNT=$it") }
    rule.until?.let { u ->
      val digits = u.filter { it.isDigit() }
      add("UNTIL=" + digits.take(8) + (if (digits.length > 8) "T" + digits.drop(8) + "00" else "") + (if (u.endsWith("Z")) "Z" else ""))
    }
    if (rule.byMonth.isNotEmpty()) add("BYMONTH=" + rule.byMonth.joinToString(","))
    if (rule.byMonthDay.isNotEmpty()) add("BYMONTHDAY=" + rule.byMonthDay.joinToString(","))
    if (rule.byDay.isNotEmpty()) add("BYDAY=" + rule.byDay.joinToString(",") { (if (it.n == 0) "" else "${it.n}") + dayCodes[it.day] })
    if (rule.bySetPos.isNotEmpty()) add("BYSETPOS=" + rule.bySetPos.joinToString(","))
    if (rule.wkst != 0) add("WKST=" + dayCodes[rule.wkst])
  }.joinToString(";")

  /** The rule with a UTC `until` turned into the event's local time (its date as written for an all-day event, whose [timeZone] is null). */
  fun local(rule: Rule, timeZone: String?): Rule {
    val until = rule.until
    return when {
      until == null || until.length == 10 -> rule
      timeZone == null -> rule.copy(until = until.take(10))
      !until.endsWith("Z") -> rule
      else -> rule.copy(until = Zones.toLocal(Zones.toEpoch(until.take(16), "UTC"), timeZone))
    }
  }

  // ---------- Expanding ----------

  /** 9999-12-31: nothing repeats beyond it. */
  private const val MAX_DAY = 2932896L

  /** A rule that matched nothing in this many periods in a row (30 February) never will. */
  private const val MAX_EMPTY = 20_000

  /** One step of a rule: the day period k begins on, the days it gives (sorted), and the period a later day is in. */
  private interface Periods {
    fun begin(k: Long): Long
    fun days(k: Long): List<Long>
    fun index(day: Long): Long
  }

  /** Is [day] one of the rule's weekdays, counted within lo..hi (its month or year)? */
  private fun onRuleDay(rule: Rule, day: Long, lo: Long, hi: Long): Boolean {
    val weekday = Cal.weekday(day)
    return rule.byDay.any {
      it.day == weekday && (it.n == 0 || if (it.n > 0) (day - lo) / 7 + 1 == it.n.toLong() else (hi - day) / 7 + 1 == -it.n.toLong())
    }
  }

  private fun inMonth(rule: Rule, m: Int) = rule.byMonth.isEmpty() || m in rule.byMonth

  private class Days(val rule: Rule, val first: Long) : Periods {
    override fun begin(k: Long) = first + k * rule.interval
    override fun index(day: Long) = (day - first) / rule.interval
    override fun days(k: Long): List<Long> {
      val day = begin(k)
      val (y, m, d) = Cal.fromDayNumber(rule.calendar, day)
      val ok = inMonth(rule, m) &&
        (rule.byMonthDay.isEmpty() || d in rule.byMonthDay || d - Cal.daysInMonth(rule.calendar, y, m) - 1 in rule.byMonthDay) &&
        (rule.byDay.isEmpty() || onRuleDay(rule, day, day, day))
      return if (ok) listOf(day) else emptyList()
    }
  }

  private class Weeks(val rule: Rule, first: Long) : Periods {
    private val week = first - Math.floorMod(Cal.weekday(first) - rule.wkst, 7)
    private val offsets = rule.byDay.map { it.day }.ifEmpty { listOf(Cal.weekday(first)) }.map { Math.floorMod(it - rule.wkst, 7) }.sorted()
    override fun begin(k: Long) = week + 7 * k * rule.interval
    override fun index(day: Long) = (day - week) / (7L * rule.interval)
    override fun days(k: Long) = offsets.map { begin(k) + it }.filter { inMonth(rule, Cal.fromDayNumber(rule.calendar, it).m) }
  }

  /** What months and years share: the days of a month. */
  private abstract class Months(val rule: Rule, first: Long) : Periods {
    protected val cal = rule.calendar
    protected val start = Cal.fromDayNumber(cal, first)

    /** The days of a month before BYDAY has its say. */
    protected fun monthDays(y: Int, m: Int): List<Long> {
      val len = Cal.daysInMonth(cal, y, m)
      val one = Cal.toDayNumber(cal, CalDate(y, m, 1))
      if (rule.byMonthDay.isEmpty() && rule.byDay.isNotEmpty()) return List(len) { one + it }
      return rule.byMonthDay.ifEmpty { listOf(start.d) }
        .map { if (it < 0) len + it + 1 else if (it > len && rule.skip == Skip.Backward) len else it }
        .filter { it in 1..len }.distinct().map { one + it - 1 }
    }

    protected fun onDays(days: List<Long>, lo: Long, hi: Long) = if (rule.byDay.isEmpty()) days else days.filter { onRuleDay(rule, it, lo, hi) }

    protected fun ofMonth(y: Int, m: Int): List<Long> {
      val lo = Cal.toDayNumber(cal, CalDate(y, m, 1))
      return onDays(monthDays(y, m), lo, lo + Cal.daysInMonth(cal, y, m) - 1)
    }
  }

  private class EveryMonth(rule: Rule, first: Long) : Months(rule, first) {
    private val base = start.y * 12L + start.m - 1
    private fun at(k: Long): CalDate = (base + k * rule.interval).let { CalDate(Math.floorDiv(it, 12L).toInt(), Math.floorMod(it, 12L).toInt() + 1, 1) }
    override fun begin(k: Long) = Cal.toDayNumber(cal, at(k))
    override fun index(day: Long): Long = Cal.fromDayNumber(cal, day).let { (it.y * 12L + it.m - 1 - base) / rule.interval }
    override fun days(k: Long): List<Long> = at(k).let { if (inMonth(rule, it.m)) ofMonth(it.y, it.m).sorted() else emptyList() }
  }

  private class EveryYear(rule: Rule, first: Long) : Months(rule, first) {
    private fun year(k: Long) = (start.y + k * rule.interval).toInt()
    override fun begin(k: Long) = Cal.toDayNumber(cal, CalDate(year(k), 1, 1))
    override fun index(day: Long): Long = (Cal.fromDayNumber(cal, day).y - start.y).toLong() / rule.interval
    override fun days(k: Long): List<Long> {
      val y = year(k)
      return when {
        rule.byMonth.isNotEmpty() -> rule.byMonth.flatMap { ofMonth(y, it) }
        rule.byMonthDay.isEmpty() && rule.byDay.isEmpty() -> ofMonth(y, start.m)
        // Without BYMONTH, "20MO" is the 20th Monday of the year.
        else -> onDays((1..12).flatMap { monthDays(y, it) }, begin(k), Cal.toDayNumber(cal, CalDate(y + 1, 1, 1)) - 1)
      }.sorted()
    }
  }

  /**
   * The days a rule gives from [from] to before [to] (day numbers), in order, at most [limit]. [start] is the event's start
   * (a date or local time): always the first occurrence, whether the rule matches it or not. `until` is read as local time
   * (see [local]). Lazy, and ends by itself: a far window is reached at once unless the rule has a COUNT, and a rule that
   * never matches gives up.
   */
  fun expand(rule: Rule, start: String, from: Long = Long.MIN_VALUE, to: Long = Long.MAX_VALUE, limit: Int = Int.MAX_VALUE): Sequence<Long> = sequence {
    val first = Zones.dayOf(start)
    if (to <= first || first > MAX_DAY || limit < 1) return@sequence
    var last = minOf(to - 1, MAX_DAY)
    var given = 0
    if (first >= from) {
      yield(first)
      if (++given >= limit) return@sequence
    }
    rule.until?.let { until ->
      val past = until.length > 10 && start.length > 10 && start.substring(11, 16) > until.substring(11, 16)
      last = minOf(last, Zones.dayOf(until) - if (past) 1 else 0)
    }
    var left = (rule.count ?: Int.MAX_VALUE) - 1
    val periods = when (rule.freq) {
      Freq.DAILY -> Days(rule, first)
      Freq.WEEKLY -> Weeks(rule, first)
      Freq.MONTHLY -> EveryMonth(rule, first)
      Freq.YEARLY -> EveryYear(rule, first)
    }
    var empty = 0
    // A window beyond the last day has nothing in it: no need to compute where it begins.
    if (from > last) return@sequence
    var k = if (rule.count == null) periods.index(maxOf(from, first)) else 0L
    while (periods.begin(k) <= last && empty < MAX_EMPTY) {
      var days = periods.days(k++)
      if (rule.bySetPos.isNotEmpty()) days = days.filterIndexed { i, _ -> i + 1 in rule.bySetPos || i - days.size in rule.bySetPos }
      empty++
      for (day in days) {
        if (day <= first) continue
        if (day > last || left < 1) return@sequence
        left--
        empty = 0
        if (day < from) continue
        yield(day)
        if (++given >= limit) return@sequence
      }
    }
  }

  // ---------- As text ----------

  private val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

  private fun ordinal(n: Int): String {
    if (n < 0) return if (n == -1) "last" else "${ordinal(-n)} last"
    val suffix = if (n % 100 in 11..13) "th" else listOf("th", "st", "nd", "rd").getOrElse(n % 10) { "th" }
    return "$n$suffix"
  }

  private fun ordinalDay(d: Int) = if (d < 0) "${ordinal(d)} day" else ordinal(d)

  private fun isWorkWeek(days: List<RuleDay>) = days.size == 5 && days.all { it.n == 0 && it.day < 5 }

  /** Month [m] at its shortest: 28 for February, 29 for Esfand. */
  private fun shortest(cal: Calendar, m: Int) = Cal.daysInMonth(cal, if (cal == Calendar.Jalali) 1404 else 2025, m)

  /**
   * The rule in short English: "Every 2 weeks on Mon, Wed", "Every year on 1 Farvardin (Shamsi), until 3 May 2027 ·
   * 13 Ordibehesht 1406". [start] (the event's) fills in the day a rule like FREQ=MONTHLY leaves to it.
   */
  fun describe(rule: Rule, start: String? = null): String {
    val cal = rule.calendar
    val first = start?.let { Cal.fromDayNumber(cal, Zones.dayOf(it)) }
    val unit = when (rule.freq) {
      Freq.DAILY -> "day"
      Freq.WEEKLY -> "week"
      Freq.MONTHLY -> "month"
      Freq.YEARLY -> "year"
    }
    val months = rule.byMonth.joinToString(", ") { Cal.monthName(cal, it) }
    val days = rule.byDay.sortedWith(compareBy({ it.n }, { Math.floorMod(it.day - rule.wkst, 7) }))
      .joinToString(", ") { (if (it.n == 0) "" else ordinal(it.n) + " ") + dayNames[it.day] }
    val every = if (rule.interval == 1) "Every $unit" else "Every ${rule.interval} ${unit}s"
    val inMonths = if (months.isEmpty()) "" else " in $months"

    var text = when (rule.freq) {
      Freq.DAILY -> every +
        (if (days.isEmpty()) "" else " on $days") +
        (if (rule.byMonthDay.isEmpty()) "" else " on the " + rule.byMonthDay.joinToString(", ", transform = ::ordinalDay)) + inMonths
      Freq.WEEKLY -> when {
        isWorkWeek(rule.byDay) && rule.interval == 1 -> "Every weekday (Mon–Fri)"
        days.isNotEmpty() -> "$every on $days"
        start != null -> "$every on ${dayNames[Cal.weekday(Zones.dayOf(start))]}"
        else -> every
      } + inMonths
      Freq.MONTHLY, Freq.YEARLY -> every + describeDays(rule, first, months, days)
    }
    if (cal == Calendar.Jalali && (rule.freq == Freq.MONTHLY || rule.freq == Freq.YEARLY || months.isNotEmpty())) text += " (Shamsi)"
    rule.count?.let { text += if (it == 1) ", once" else ", $it times" }
    rule.until?.let {
      val day = Zones.dayOf(it)
      val both = listOf(Calendar.Gregorian, Calendar.Jalali).map { c -> Cal.format(c, Cal.fromDayNumber(c, day)) }
      text += ", until " + (if (cal == Calendar.Jalali) both.reversed() else both).joinToString(" · ")
    }
    return text
  }

  /** The days of a monthly or yearly rule: " on 1 January, 1 July", " on the last Fri". */
  private fun describeDays(rule: Rule, first: CalDate?, months: String, days: String): String {
    val cal = rule.calendar
    val yearly = rule.freq == Freq.YEARLY
    val fromStart = first != null && rule.byMonthDay.isEmpty() && rule.byDay.isEmpty()
    val monthDays = if (fromStart) listOf(first!!.d) else rule.byMonthDay
    // The months a yearly rule names, itself or through its start.
    val named = if (rule.byMonth.isEmpty() && yearly && fromStart) listOf(first!!.m) else rule.byMonth
    val positions = rule.bySetPos.joinToString(", ", transform = ::ordinal)
    val inMonths = if (months.isEmpty()) "" else " in $months"
    if (monthDays.isNotEmpty()) {
      val text = if (yearly && named.isNotEmpty() && positions.isEmpty() && monthDays.all { it > 0 } && monthDays.size * named.size <= 6) {
        " on " + named.flatMap { m -> monthDays.map { "$it ${Cal.monthName(cal, m)}" } }.joinToString(", ")
      } else {
        " on the " + (if (positions.isEmpty()) "" else "$positions of the ") + monthDays.joinToString(", ", transform = ::ordinalDay) +
          if (yearly) " of ${months.ifEmpty { "every month" }}" else inMonths
      }
      val shortestMonth = named.ifEmpty { listOf(2, 12) }.minOf { shortest(cal, it) }
      return text + (if (rule.skip == Skip.Backward && monthDays.any { it > shortestMonth }) " or the last day" else "") +
        if (days.isEmpty()) "" else ", when it is $days"
    }
    if (days.isEmpty()) return inMonths
    val plain = rule.byDay.all { it.n == 0 }
    val text = when {
      positions.isEmpty() -> if (plain) " on $days" else " on the $days"
      isWorkWeek(rule.byDay) -> " on the $positions weekday"
      plain && rule.byDay.size == 7 -> " on the $positions day"
      else -> " on the $positions of $days"
    }
    return text + when {
      !yearly -> inMonths
      months.isNotEmpty() -> if (plain && positions.isEmpty()) inMonths else " of $months"
      plain && positions.isEmpty() -> ""
      else -> " of the year"
    }
  }

  // ---------- Presets ----------

  /**
   * The usual ways to repeat an event that starts on [start], in the order to show them: daily, weekly, weekdays (Mon–Fri
   * starts only), monthly, monthlyWeekday, monthlyLastWeekday, monthlyShamsi, yearly, yearlyShamsi. A day that some months
   * don't have (31, 29 February, 30 Esfand) falls back to the month's last day.
   */
  fun presets(start: String): List<RulePreset> {
    val n = Zones.dayOf(start)
    val g = Cal.fromDayNumber(Calendar.Gregorian, n)
    val j = Cal.fromDayNumber(Calendar.Jalali, n)
    val day = Cal.weekday(n)
    val nth = (g.d + 6) / 7
    fun skip(tooLong: Boolean) = if (tooLong) Skip.Backward else Skip.Omit
    return buildList {
      fun add(id: String, rule: Rule) = add(RulePreset(id, format(rule), describe(rule)))
      add("daily", Rule(Freq.DAILY))
      add("weekly", Rule(Freq.WEEKLY, byDay = listOf(RuleDay(day))))
      if (day < 5) add("weekdays", Rule(Freq.WEEKLY, byDay = (0..4).map { RuleDay(it) }))
      add("monthly", Rule(Freq.MONTHLY, byMonthDay = listOf(g.d), skip = skip(g.d > 28)))
      if (nth < 5) add("monthlyWeekday", Rule(Freq.MONTHLY, byDay = listOf(RuleDay(day, nth))))
      if (g.d + 7 > Cal.daysInMonth(Calendar.Gregorian, g.y, g.m)) add("monthlyLastWeekday", Rule(Freq.MONTHLY, byDay = listOf(RuleDay(day, -1))))
      add("monthlyShamsi", Rule(Freq.MONTHLY, calendar = Calendar.Jalali, byMonthDay = listOf(j.d), skip = skip(j.d > 29)))
      add("yearly", Rule(Freq.YEARLY, byMonth = listOf(g.m), byMonthDay = listOf(g.d), skip = skip(g.d > shortest(Calendar.Gregorian, g.m))))
      add("yearlyShamsi", Rule(Freq.YEARLY, calendar = Calendar.Jalali, byMonth = listOf(j.m), byMonthDay = listOf(j.d), skip = skip(j.d > shortest(Calendar.Jalali, j.m))))
    }
  }
}
