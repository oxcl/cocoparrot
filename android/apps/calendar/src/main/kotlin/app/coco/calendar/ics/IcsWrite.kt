package app.coco.calendar.ics

import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.core.Response
import app.coco.core.alarm.AlarmStyle
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Zones
import java.time.Instant

/** Writing .ics files, as every calendar program reads them. */
object IcsWrite {
  private const val PROD_ID = "-//Coco//Coco Calendar//EN"
  private val DAY_CODES = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")

  /** Events (a series with the rows that replace its occurrences, or many) as an .ics file. [now] is its DTSTAMP. */
  fun write(events: List<Event>, now: Long, method: String = "PUBLISH", name: String? = null): String {
    val series = events.filter { it.originalStart == null }.associateBy { it.uid }
    val lines = buildList {
      addAll(listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:$PROD_ID", "CALSCALE:GREGORIAN", "METHOD:$method"))
      if (name != null) add("X-WR-CALNAME:${escape(name)}")
      addAll(timeZones(events))
      for (e in events) addAll(eventLines(e, series[e.uid].takeIf { e.originalStart != null }, now))
      add("END:VCALENDAR")
    }
    return lines.joinToString("") { "${fold(it)}\r\n" }
  }

  // ---------- Text ----------

  /** Splits a line at 75 octets; a character is never cut. */
  private fun fold(line: String): String = buildString {
    var bytes = 0
    var i = 0
    while (i < line.length) {
      val code = line.codePointAt(i)
      val size = if (code < 0x80) 1 else if (code < 0x800) 2 else if (code < 0x10000) 3 else 4
      if (bytes + size > 75) {
        append("\r\n ")
        bytes = 1
      }
      appendCodePoint(code)
      bytes += size
      i += Character.charCount(code)
    }
  }

  /** Without control characters: a line break in a value would start a new property. */
  private fun oneLine(s: String) = s.filterNot { (it < ' ' && it != '\t') || it == '\u007f' }

  private val SPECIAL = Regex("[\\\\;,]")
  private fun escape(s: String) = s.lines().joinToString("\\n") { line -> SPECIAL.replace(oneLine(line)) { "\\" + it.value } }

  /** A parameter's value: quoted when needed, with RFC 6868's ^ for quotes and line breaks. */
  private fun param(s: String): String {
    val text = oneLine(s.replace("^", "^^").replace("\"", "^'").lines().joinToString("^n"))
    return if (text.any { it in ",;:" }) "\"$text\"" else text
  }

  private val NOT_IN_ADDRESS = Regex("""[\s\p{Z}\x00-\x1f\x7f]""")
  private fun address(name: String, email: String) = (if (name.isEmpty()) "" else ";CN=${param(name)}") + ":mailto:" + NOT_IN_ADDRESS.replace(email, "")

  // ---------- Times ----------

  private fun digits(local: String) = local.replace("-", "").replace(":", "") + if (local.length > 10) "00" else ""
  private val UTC = Regex("(Etc/)?(UTC|GMT)")
  private fun zoneOf(timeZone: String) = timeZone.takeIf { Zones.isTimeZone(it) && !UTC.matches(it) }

  /** `;TZID=Europe/Berlin:20261224T183000`, `;VALUE=DATE:20261224` or `:20261224T173000Z`. */
  private fun timeValue(locals: List<String>, allDay: Boolean, timeZone: String): String {
    if (allDay) return ";VALUE=DATE:" + locals.joinToString(",") { digits(it.take(10)) }
    val zone = zoneOf(timeZone) ?: return ":" + locals.joinToString(",") { "${digits(it)}Z" }
    return ";TZID=$zone:" + locals.joinToString(",", transform = ::digits)
  }

  /** The rule as other programs want it: UNTIL in UTC, or a date for an all-day event. */
  private fun rruleValue(event: Event): String? {
    val rule = event.rrule?.let(Recurrence::parse) ?: return null
    val until = Recurrence.local(rule, event.timeZone.takeUnless { event.allDay }).until ?: return Recurrence.format(rule)
    if (event.allDay) return Recurrence.format(rule.copy(until = until))
    val at = Zones.toEpoch(if (until.length == 10) "${until}T23:59" else until, event.timeZone)
    return Recurrence.format(rule.copy(until = "${Zones.toLocal(at, "UTC")}Z"))
  }

  // ---------- VTIMEZONE ----------

  /** [local]: when it happens, on the wall clock before it. The offsets are in seconds. */
  private data class Change(val local: String, val before: Int, val after: Int) {
    val year get() = local.take(4).toInt()
  }

  private const val YEAR = 31_556_952_000L

  /** Changes this many years after the last event decide whether a zone follows a yearly rule. */
  private const val YEARS_AHEAD = 10

  private fun two(n: Int) = n.toString().padStart(2, '0')

  private fun offsetText(seconds: Int): String {
    val s = Math.abs(seconds)
    return (if (seconds < 0) "-" else "+") + two(s / 3600) + two(s / 60 % 60) + if (s % 60 != 0) two(s % 60) else ""
  }

  private fun observance(c: Change, daylight: Boolean, rrule: String? = null): List<String> {
    val kind = if (daylight) "DAYLIGHT" else "STANDARD"
    return listOfNotNull("BEGIN:$kind", "DTSTART:${digits(c.local)}", "TZOFFSETFROM:${offsetText(c.before)}", "TZOFFSETTO:${offsetText(c.after)}", rrule?.let { "RRULE:$it" }, "END:$kind")
  }

  private class YearlyChange(val date: CalDate, val day: Int, val last: Boolean, val change: Change) {
    val nth get() = (date.d + 6) / 7
  }

  /** The yearly rule that gives exactly these changes ("last Sunday of March, 02:00"), one a year; null when there is none. */
  private fun yearlyRule(changes: List<Change>): String? {
    val at = changes.map { c ->
      val day = Zones.dayOf(c.local)
      val date = Cal.fromDayNumber(Calendar.Gregorian, day)
      YearlyChange(date, Cal.weekday(day), Cal.fromDayNumber(Calendar.Gregorian, day + 7).m != date.m, c)
    }
    val a = at.firstOrNull() ?: return null
    val same = at.withIndex().all { (i, b) ->
      b.date.y == a.date.y + i && b.date.m == a.date.m && b.day == a.day && b.change.local.drop(11) == a.change.local.drop(11) && b.change.after == a.change.after && b.change.before == a.change.before
    }
    val n = if (!same) return null else if (at.all { it.last }) -1 else if (at.all { it.nth == a.nth }) a.nth else return null
    return "FREQ=YEARLY;BYMONTH=${a.date.m};BYDAY=$n${DAY_CODES[a.day]}"
  }

  private fun changesOf(zone: String, from: Long, to: Long): List<Change> {
    val rules = Zones.of(zone).rules
    return generateSequence(rules.nextTransition(Instant.ofEpochMilli(from - 1))) { rules.nextTransition(it.instant) }
      .takeWhile { it.instant.toEpochMilli() < to }
      .map { t -> Change(Zones.wallText(Math.floorDiv(t.toEpochSecond() + t.offsetBefore.totalSeconds, 60L)), t.offsetBefore.totalSeconds, t.offsetAfter.totalSeconds) }
      .toList()
  }

  /** A VTIMEZONE that is right from the year of [from] to at least that of [to] (local times). */
  private fun timeZoneLines(zone: String, from: String, to: String): List<String> {
    // Before 1900 there was no daylight saving, and nobody can know it for 2200.
    val firstYear = from.take(4).toInt().coerceIn(1900, 2200)
    val newYear = "$firstYear-01-01T00:00"
    val begin = Zones.toEpoch(newYear, zone)
    val lastYear = maxOf(minOf(to.take(4).toInt(), 2200), firstYear) + YEARS_AHEAD
    val changes = changesOf(zone, begin, begin + (lastYear - firstYear + 1) * YEAR).filter { it.year <= lastYear }
    val offset = (IcsZones.offsetAt(begin, zone) / 1000).toInt()

    // As early as possible the changes follow two yearly rules; the ones before are written one by one.
    var regularFrom = Int.MAX_VALUE
    var rules = emptyMap<Boolean, String>()
    for (year in firstYear..lastYear - 5) {
      val rest = changes.filter { it.year >= year }
      if (rest.size != 2 * (lastYear - year + 1)) continue
      val up = yearlyRule(rest.filter { it.after > it.before }) ?: continue
      val down = yearlyRule(rest.filter { it.after < it.before }) ?: continue
      regularFrom = year
      rules = mapOf(true to up, false to down)
      break
    }
    val done = HashSet<Boolean>()
    return buildList {
      add("BEGIN:VTIMEZONE")
      add("TZID:$zone")
      addAll(observance(Change(newYear, offset, offset), changes.isNotEmpty() && changes[0].after < offset))
      for (c in changes) {
        val daylight = c.after > c.before
        if (c.year < regularFrom) addAll(observance(c, daylight))
        else if (done.add(daylight)) addAll(observance(c, daylight, rules[daylight]))
      }
      add("END:VTIMEZONE")
    }
  }

  /** A VTIMEZONE for every zone the events use, over the years they need it. */
  private fun timeZones(events: List<Event>): List<String> =
    events.filter { !it.allDay }.groupBy { zoneOf(it.timeZone) }.flatMap { (zone, used) ->
      if (zone == null) emptyList() else timeZoneLines(zone, used.minOf { e -> e.originalStart?.takeIf { it < e.start } ?: e.start }, used.maxOf { it.end })
    }

  // ---------- Events ----------

  private fun alarmLines(alert: Alert, title: String): List<String> = buildList {
    val loud = alert.style == AlarmStyle.ALARM
    add("BEGIN:VALARM")
    add("ACTION:${if (loud) "AUDIO" else "DISPLAY"}")
    add("TRIGGER:${if (alert.before > 0) "-" else ""}PT${Math.abs(alert.before)}M")
    if (!loud) add("DESCRIPTION:${escape(title.ifEmpty { "Reminder" })}")
    if (alert.style != AlarmStyle.NOTIFICATION && alert.nagMax > 0) {
      add("REPEAT:${alert.nagMax}")
      add("DURATION:PT${alert.nagEveryMin}M")
    }
    add("END:VALARM")
  }

  private fun partstat(response: Response) = if (response == Response.NEEDS_ACTION) "NEEDS-ACTION" else response.name

  private fun eventLines(e: Event, series: Event?, now: Long): List<String> = buildList {
    add("BEGIN:VEVENT")
    add("UID:${escape(e.uid)}")
    add("DTSTAMP:${digits(Zones.toLocal(now, "UTC"))}Z")
    add("SEQUENCE:${e.sequence}")
    if (e.originalStart != null) (series ?: e).let { add("RECURRENCE-ID${timeValue(listOf(e.originalStart), it.allDay && e.originalStart.length == 10, it.timeZone)}") }
    add("DTSTART${timeValue(listOf(e.start), e.allDay, e.timeZone)}")
    add("DTEND${timeValue(listOf(e.end), e.allDay, e.timeZone)}")
    val rrule = rruleValue(e)
    if (rrule != null) add("RRULE:$rrule")
    if (rrule != null && e.exdates.isNotEmpty()) add("EXDATE${timeValue(e.exdates, e.allDay, e.timeZone)}")
    add("SUMMARY:${escape(e.title)}")
    if (e.location.isNotEmpty()) add("LOCATION:${escape(e.location)}")
    if (e.notes.isNotEmpty()) add("DESCRIPTION:${escape(e.notes)}")
    if (e.url.isNotEmpty()) add("URL:${oneLine(e.url)}")
    add("STATUS:${e.status.name}")
    add("TRANSP:${if (e.busy) "OPAQUE" else "TRANSPARENT"}")
    e.organizer?.let { add("ORGANIZER${address(it.name, it.email)}") }
    for (a in e.attendees) add("ATTENDEE;PARTSTAT=${partstat(a.status)}${address(a.name, a.email)}")
    for (alert in e.alerts.orEmpty()) addAll(alarmLines(alert, e.title))
    add("END:VEVENT")
  }
}
