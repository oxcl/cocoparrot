package app.coco.calendar.ics

import app.coco.calendar.core.Alert
import app.coco.calendar.core.Attendee
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventStatus
import app.coco.calendar.core.Organizer
import app.coco.calendar.core.Response
import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Freq
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Rule
import app.coco.core.calendar.Zones
import java.net.URLDecoder

/**
 * Reading .ics files. They come from strangers: the size and every list are bounded, all text handling is linear, nothing
 * is run or fetched, and whatever can't be read becomes a note instead of an error.
 */
object IcsParse {
  private const val MAX_EVENTS = 2000
  private const val MAX_TITLE = 500
  private const val MAX_LOCATION = 1000
  private const val MAX_NOTES = 20_000
  private const val MAX_ATTENDEES = 200
  private const val MAX_ALERTS = 10
  private const val MAX_EXDATES = 2000
  private const val MAX_REPORTED = 50

  /** No zone's name is longer. */
  private const val MAX_TZID = 200

  private class Prop(val name: String, val params: Map<String, String>, val value: String)

  private class Component(val name: String) {
    val props = ArrayList<Prop>()
    val children = ArrayList<Component>()
    fun prop(name: String) = props.firstOrNull { it.name == name }
    fun all(name: String) = props.filter { it.name == name }
    fun value(name: String) = prop(name)?.value?.trim().orEmpty()
  }

  // ---------- Lines ----------

  private fun tooBig(text: String): Boolean {
    if (text.length > MAX_ICS_BYTES) return true
    // Half of a surrogate pair counts 2, so the pair is its 4 bytes.
    return text.sumOf { c -> (if (c.code < 0x80) 1 else if (c.code < 0x800 || c.isSurrogate()) 2 else 3).toInt() } > MAX_ICS_BYTES
  }

  /** The content lines, unfolded. Blank lines (some mail gateways add them) are dropped. */
  private fun unfold(text: String): List<String> {
    val out = ArrayList<StringBuilder>()
    for (line in text.removePrefix("\uFEFF").lineSequence()) {
      if (line.isEmpty()) continue
      if ((line[0] == ' ' || line[0] == '\t') && out.isNotEmpty()) out.last().append(line, 1, line.length)
      else out += StringBuilder(line)
    }
    return out.map { it.toString() }
  }

  private val CARET = Regex("\\^([n^'])")

  /** `NAME;PARAM="a:b",c;X=y:value`, read character by character; null for a line that isn't one. */
  private fun parseLine(line: String): Prop? {
    var i = 0
    fun until(stops: String): String {
      val from = i
      while (i < line.length && line[i] !in stops) i++
      return line.substring(from, i)
    }
    fun at(c: Char) = i < line.length && line[i] == c
    // "item1.DTSTART" (a group) is legal in vCards and turns up here too.
    val name = until(";:").trim().uppercase().substringAfterLast('.')
    val params = HashMap<String, String>()
    while (at(';')) {
      i++
      val key = until("=;:").trim().uppercase()
      val value = StringBuilder()
      if (at('=')) {
        i++
        while (i < line.length && !at(';') && !at(':')) {
          if (at('"')) {
            i++
            value.append(until("\""))
            i++
          } else {
            value.append(until("\";:"))
          }
        }
      }
      // RFC 6868: ^n, ^^ and ^' are a line break, a caret and a quote.
      if (key.isNotEmpty()) params[key] = CARET.replace(value) { m -> when (m.groupValues[1]) { "n" -> "\n"; "'" -> "\""; else -> "^" } }
    }
    return if (name.isNotEmpty() && at(':')) Prop(name, params, line.substring(i + 1)) else null
  }

  private val KEPT = setOf("VCALENDAR", "VEVENT", "VTIMEZONE", "STANDARD", "DAYLIGHT", "VALARM")

  /** [truncated]: the file ends inside a component. */
  private class Tree(val calendars: List<Component>, val other: Map<String, Int>, val truncated: Boolean)

  /** The VCALENDARs of a file, with only the components that matter here. */
  private fun readTree(text: String): Tree {
    val calendars = ArrayList<Component>()
    val other = LinkedHashMap<String, Int>()
    val stack = ArrayList<Component>()
    fun cut(size: Int) {
      while (stack.size > size) stack.removeAt(stack.lastIndex)
    }
    // Inside a component that is not kept: its name.
    var skipping: String? = null
    for (line in unfold(text)) {
      val p = parseLine(line) ?: continue
      val begins = p.name == "BEGIN"
      if (!begins && p.name != "END") {
        if (skipping == null) stack.lastOrNull()?.props?.add(p)
        continue
      }
      val name = p.value.trim().uppercase()
      // An event is never inside anything else than its calendar: what is still being skipped has lost its END.
      if (begins && (name == "VEVENT" || name == "VCALENDAR")) skipping = null
      if (!begins) {
        if (skipping != null) {
          if (name == skipping) skipping = null
          continue
        }
        // An END closes everything left open inside it; one that closes nothing is ignored.
        val at = stack.indexOfLast { it.name == name }
        if (at >= 0) cut(at)
        continue
      }
      if (skipping != null) continue
      if (name !in KEPT) {
        if (stack.size == 1) other[name] = (other[name] ?: 0) + 1
        if (stack.isNotEmpty()) skipping = name
        continue
      }
      val component = Component(name)
      if (name == "VCALENDAR") {
        stack.clear()
        calendars += component
      } else {
        // Events and zones are right in the calendar: one that begins inside another means its END is missing.
        if (name == "VEVENT" || name == "VTIMEZONE") cut(1)
        val parent = stack.lastOrNull() ?: continue
        // Calendar, event, alarm: nothing real is deeper.
        if (stack.size > 2) {
          skipping = name
          continue
        }
        parent.children += component
      }
      stack += component
    }
    return Tree(calendars, other, stack.isNotEmpty())
  }

  // ---------- Values ----------

  private val ESCAPED = Regex("""\\([\\;,nN"])""")
  private val SPACES = Regex("""[\s\p{Z}]+""")

  private fun unescape(s: String) = ESCAPED.replace(s) { m -> m.groupValues[1].let { if (it == "n" || it == "N") "\n" else it } }

  /** Text without control characters, at most [max] long, never cut inside a character. */
  private fun clean(s: String, max: Int, onCut: () -> Unit = {}): String {
    val text = s.filterNot { (it < ' ' && it != '\t' && it != '\n') || it == '\u007f' }.trim()
    if (text.length <= max) return text
    onCut()
    return text.take(if (text[max - 1].isHighSurrogate()) max - 1 else max)
  }

  /** A date or a wall-clock time in a zone. */
  private data class When(val date: Boolean, val local: String, val timeZone: String)

  private class Time(val date: Boolean, val local: String, val utc: Boolean)

  private val TIME = Regex("([0-9]{4})([0-9]{2})([0-9]{2})(?:T([0-9]{2})([0-9]{2})(?:[0-9]{2})?(Z?))?", RegexOption.IGNORE_CASE)

  /** `20261224` or `20261224T183000Z`, in local form; [Time.utc] says it had the Z. */
  private fun parseTime(value: String): Time? {
    val text = value.trim()
    val g = (if (text.length > 16) return null else TIME.matchEntire(text) ?: return null).groupValues
    val (y, m, d) = listOf(g[1], g[2], g[3]).map { it.toInt() }
    if (y < 1600 || m !in 1..12 || d < 1 || d > Cal.daysInMonth(Calendar.Gregorian, y, m)) return null
    val date = "${g[1]}-${g[2]}-${g[3]}"
    if (g[4].isEmpty()) return Time(true, date, false)
    return if (g[4].toInt() > 23 || g[5].toInt() > 59) null else Time(false, "${date}T${g[4]}:${g[5]}", g[6].isNotEmpty())
  }

  private val DURATION = Regex("([+-])?P(?:([0-9]{1,5})W)?(?:([0-9]{1,5})D)?(?:T(?:([0-9]{1,6})H)?(?:([0-9]{1,7})M)?(?:([0-9]{1,9})S)?)?", RegexOption.IGNORE_CASE)

  /** Minutes of an RFC 5545 duration (`-PT15M`, `P1DT2H`), or null. */
  private fun parseDuration(value: String): Long? {
    val m = DURATION.matchEntire(value.trim()) ?: return null
    val (w, d, h, mi, s) = m.groupValues.drop(2).map { it.toLongOrNull() ?: 0 }
    val minutes = w * 10080 + d * 1440 + h * 60 + mi + s / 60
    return if (m.groupValues[1] == "-") -minutes else minutes
  }

  // ---------- Time zones ----------

  /** Zones tried first for a VTIMEZONE without a known name, so that the offsets of Berlin give Berlin. */
  private val LIKELY_ZONES = listOf("Europe/Berlin", "Europe/London", "America/New_York", "America/Chicago", "America/Denver", "America/Los_Angeles", "Asia/Tehran")

  /** The middle of the months in which nobody changes the clock. */
  private val SEASONS = listOf("01-15", "02-15", "05-15", "06-15", "07-15", "08-15", "12-15")

  /** Matching costs time: a file with more unknown zones than this gets only their offsets. */
  private const val MAX_MATCHED = 20

  /** The usual spelling of a zone written all in lower or upper case. */
  private fun spelled(name: String, zone: String) = if (name == name.lowercase() || ('/' in name && name == name.uppercase())) zone else name

  /** What a zone's name says by itself: IANA, Windows, or a path that ends in an IANA name. */
  private fun namedZone(tzid: String): String? {
    val name = tzid.trim().take(MAX_TZID)
    IcsZones.find(name)?.let { return spelled(name, it) }
    WINDOWS_ZONES[name.lowercase()]?.let { return it }
    if (name.equals("tzone://microsoft/utc", ignoreCase = true)) return "UTC"
    // "/freeassociation.sourceforge.net/Tzfile/Europe/Berlin", "/mozilla.org/20050126_1/America/Argentina/Buenos_Aires"
    val path = name.split('/')
    for (n in listOf(3, 2, 1)) {
      if (path.size <= n) continue
      val end = path.takeLast(n).joinToString("/")
      IcsZones.find(end)?.let { return spelled(end, it) }
    }
    return null
  }

  private val OFFSET = Regex("([+-])([0-9]{2})([0-9]{2})(?:[0-9]{2})?")

  private fun offsetMinutes(value: String): Long? {
    val g = (OFFSET.matchEntire(value.trim()) ?: return null).groupValues
    return (if (g[1] == "-") -1 else 1) * (g[2].toLong() * 60 + g[3].toLong())
  }

  /** From this wall-clock minute on, this offset (minutes) holds. */
  private class Onset(val wall: Long, val offset: Long)

  /** The last of the sorted onsets at or before [wall]. */
  private fun lastOnset(onsets: List<Onset>, wall: Long): Onset? {
    var lo = 0
    var hi = onsets.size
    while (lo < hi) {
      val mid = (lo + hi) / 2
      if (onsets[mid].wall <= wall) lo = mid + 1 else hi = mid
    }
    return onsets.getOrNull(lo - 1)
  }

  /** The offsets a VTIMEZONE describes. */
  private class OffsetTable(zone: Component) {
    private class Yearly(val rule: Rule, val start: String, val time: Long, val offset: Long)

    private val fixed = ArrayList<Onset>()
    private val rules = ArrayList<Yearly>()
    private val years = HashMap<Int, List<Onset>>()

    init {
      for (c in zone.children.take(100)) {
        val start = parseTime(c.value("DTSTART")) ?: continue
        val offset = offsetMinutes(c.value("TZOFFSETTO")) ?: continue
        fixed += Onset(Zones.wallMinutes(start.local), offset)
        for (p in c.all("RDATE").take(100)) {
          for (v in p.value.splitToSequence(',').take(100)) parseTime(v)?.let { fixed += Onset(Zones.wallMinutes(it.local), offset) }
        }
        val rule = Recurrence.parse(c.value("RRULE")) ?: continue
        // Nobody changes the clock on another rhythm. COUNT would make a far year slow to reach, and isn't used here.
        if (rule.freq == Freq.YEARLY) rules += Yearly(rule.copy(count = null), start.local, Zones.wallMinutes(start.local) - Zones.dayOf(start.local) * 1440, offset)
      }
      fixed.sortBy { it.wall }
    }

    /** The offset at a wall-clock minute, null for a table without any. */
    fun at(wall: Long): Long? {
      val year = Cal.fromDayNumber(Calendar.Gregorian, Math.floorDiv(wall, 1440L)).y
      val repeated = years.getOrPut(year) {
        rules.flatMap { r ->
          // A rule that ended long ago still decides what holds after it.
          val from = minOf(Zones.dayOf("${year - 1}-01-01"), r.rule.until?.let { Zones.dayOf(it) - 800 } ?: Long.MAX_VALUE)
          Recurrence.expand(r.rule, r.start, from, Zones.dayOf("$year-12-31") + 1, 12).map { Onset(it * 1440 + r.time, r.offset) }.toList()
        }.sortedBy { it.wall }
      }
      val a = lastOnset(fixed, wall)
      val b = lastOnset(repeated, wall)
      return (if (a != null && b != null) (if (a.wall > b.wall) a else b) else a ?: b ?: fixed.firstOrNull())?.offset
    }
  }

  /** A TZID as it is looked up, cut before anything else reads it: it is repeated for every time of a list. */
  private fun tzidOf(text: String) = text.take(MAX_TZID).trim()

  private class Budget(var matches: Int = MAX_MATCHED)

  private class Table(val offsets: OffsetTable, val location: String)

  private val PLAIN_OFFSET = Regex("(?:UTC|GMT)?[\\s\\p{Z}]?([+-])([0-9]{1,2}):?([0-9]{2})?", RegexOption.IGNORE_CASE)

  /** The zones of one VCALENDAR. [fallback] is for floating times and zones nobody knows. */
  private class FileZones(calendar: Component, val fallback: String, private val budget: Budget, private val note: (String) -> Unit) {
    private val tables = calendar.children.filter { it.name == "VTIMEZONE" }.associate { tzidOf(it.value("TZID")) to Table(OffsetTable(it), it.value("X-LIC-LOCATION")) }
    private val found = HashMap<String, String?>()

    /** The TZIDs whose zone was guessed from their offsets. */
    private val guessed = HashSet<String>()

    /** A date-time value with its TZID as a wall-clock time in an IANA zone. */
    fun time(value: String, params: Map<String, String>): When? {
      val t = parseTime(value) ?: return null
      if (t.date) return When(true, t.local, fallback)
      if (t.utc) return When(false, t.local, "UTC")
      val tzid = tzidOf(params["TZID"].orEmpty())
      if (tzid.isEmpty()) return When(false, t.local, fallback)
      val zone = zone(tzid, t.local.take(4).toInt())
      // A guess counts only where the file's own table says the same.
      val agrees = zone != null && (tzid !in guessed || agree(zone, t.local, tables.getValue(tzid).offsets.at(Zones.wallMinutes(t.local))))
      return if (agrees) When(false, t.local, zone!!) else byOffset(tzid, t.local)
    }

    private fun agree(zone: String, local: String, offset: Long?) = offset != null && IcsZones.offsetAt(Zones.toEpoch(local, zone), zone) == offset * 60_000

    /** The IANA zone a TZID stands for; null when only its offsets are known. */
    private fun zone(tzid: String, year: Int): String? = found.getOrPut(tzid) {
      val table = tables[tzid]
      namedZone(tzid) ?: table?.let { namedZone(it.location) } ?: table?.let { match(it.offsets, year) }?.also { guessed += tzid } ?: NONE
    }.takeIf { it != NONE }

    /** The zone with the same offsets as a VTIMEZONE on every day of the year, or else one with the same summer and winter time. */
    private fun match(table: OffsetTable, year: Int): String? {
      if (budget.matches-- <= 0) return null
      val y = year.coerceIn(1990, 2037)
      val newYear = Zones.dayOf("$y-01-01")
      val daily = List(365) { "${Zones.isoDay(newYear + it)}T12:00" }
      for (days in listOf(daily, SEASONS.map { "$y-${it}T12:00" })) {
        val want = days.map { it to table.at(Zones.wallMinutes(it)) }
        (listOf(fallback) + LIKELY_ZONES + WINDOWS_ZONES.values).firstOrNull { zone -> want.all { (local, offset) -> agree(zone, local, offset) } }?.let { return it }
      }
      return null
    }

    private fun byOffset(tzid: String, local: String): When {
      val wall = Zones.wallMinutes(local)
      // "GMT+0100", "UTC-5"
      val offset = tables[tzid]?.offsets?.at(wall) ?: PLAIN_OFFSET.matchEntire(tzid)?.groupValues?.let { offsetMinutes(it[1] + it[2].padStart(2, '0') + it[3].ifEmpty { "00" }) }
      if (offset == null) {
        note("The time zone \"${clean(tzid, 60)}\" is unknown; its times are read as $fallback")
        return When(false, local, fallback)
      }
      // Etc's signs are the other way round. Without a whole hour there is no such zone: the time moves to UTC.
      if (offset % 60 == 0L && offset in -720..840) return When(false, local, if (offset == 0L) "UTC" else "Etc/GMT${if (offset > 0) "-" else "+"}${Math.abs(offset / 60)}")
      return When(false, Zones.wallText(wall - offset), "UTC")
    }
  }

  private const val NONE = ""

  /** The same moment on the wall clock of another zone. */
  private fun inZone(w: When, timeZone: String) = if (w.timeZone == timeZone) w.local else Zones.toLocal(Zones.toEpoch(w.local, w.timeZone), timeZone)

  /** A start of an occurrence (EXDATE, RECURRENCE-ID) in the form and zone its series uses. */
  private fun asStartOf(w: When, allDay: Boolean, start: String, timeZone: String): String = when {
    allDay -> w.local.take(10)
    w.date -> w.local + start.drop(10)
    else -> inZone(w, timeZone)
  }

  // ---------- Events ----------

  private val NOT_IN_ADDRESS = Regex("""[\s\p{Z}<>"]""")
  private val ADDRESS = Regex("[^@]+@[^@]+")

  /** An address of ATTENDEE or ORGANIZER; null when there is none. */
  private fun mailbox(p: Prop): Organizer? {
    // The last mailto: also survives an unquoted CN with a colon in it.
    val at = p.value.lastIndexOf("mailto:", ignoreCase = true)
    var email = if (at >= 0) p.value.substring(at + 7) else p.params["EMAIL"] ?: p.value
    // When that fails it was not encoded after all.
    if ('%' in email) email = runCatching { URLDecoder.decode(email.replace("+", "%2B"), "UTF-8") }.getOrDefault(email)
    email = NOT_IN_ADDRESS.replace(clean(email, 320), "")
    if (!ADDRESS.matches(email)) return null
    val name = SPACES.replace(clean(unescape(p.params["CN"].orEmpty()), 200), " ")
    return Organizer(if (name.equals(email, ignoreCase = true)) "" else name, email)
  }

  /** VALARMs as alerts; null when the event has none, so its calendar's apply. */
  private fun readAlerts(event: Component, note: (String) -> Unit): List<Alert>? {
    val befores = LinkedHashSet<Int>()
    for (alarm in event.children) {
      val action = alarm.value("ACTION").uppercase()
      // Apple writes a placeholder with ACTION:NONE that means "the default".
      if (alarm.name != "VALARM" || action == "NONE") continue
      if (action != "DISPLAY" && action != "AUDIO") {
        note("has a reminder of the kind ${clean(action, 20).ifEmpty { "(none)" }} that is left out")
        continue
      }
      val minutes = alarm.prop("TRIGGER")?.takeIf { it.params["RELATED"]?.uppercase() != "END" }?.let { parseDuration(it.value) }
      if (minutes == null || minutes > 1440 || minutes < -40_320) {
        note("has a reminder that is not counted from the start, or too far from it; it is left out")
        continue
      }
      befores += -minutes.toInt()
    }
    if (befores.isEmpty()) return null
    if (befores.size > MAX_ALERTS) note("has more than $MAX_ALERTS reminders; the rest is left out")
    return befores.take(MAX_ALERTS).map { Alert(it) }
  }

  /** A stable id for an event without a UID, so that reading the file again finds the same one (FNV-1a, twice). */
  private fun madeUpUid(text: String): String {
    fun hash(seed: UInt) = text.fold(seed) { h, c -> (h xor c.code.toUInt()) * 0x01000193u }.toString(16).padStart(8, '0')
    return "${hash(0x811c9dc5u)}${hash(0x9747b28cu)}@ics.coco"
  }

  /** [replaces]: RECURRENCE-ID as it was written; its form depends on the series. */
  private class Read(val event: Event, val replaces: When?)

  private val WEB_LINK = Regex("""https?://[^\s\p{Z}]+""", RegexOption.IGNORE_CASE)
  private val SEQUENCE = Regex("[0-9]{1,9}")

  private fun readEvent(c: Component, zones: FileZones, method: String, report: (String) -> Unit): Read? {
    val title = SPACES.replace(clean(unescape(c.value("SUMMARY")), Int.MAX_VALUE), " ")
    // Once: an event can have as many notes as it has lines.
    val shortTitle = clean(title, 60).ifEmpty { "(no title)" }
    val note = { text: String -> report("\"$shortTitle\" $text") }
    fun long(what: String): () -> Unit = { note("has a very long $what; the end is left out") }

    val begin = c.prop("DTSTART")?.let { zones.time(it.value, it.params) }
    if (begin == null) {
      note("has no start that can be read; it is left out")
      return null
    }
    val finish = c.prop("DTEND")?.let { zones.time(it.value, it.params) }
    val duration = parseDuration(c.value("DURATION"))

    // Outlook marks some all-day events only by this and midnights.
    val outlookAllDay = c.value("X-MICROSOFT-CDO-ALLDAYEVENT").uppercase() == "TRUE" && begin.local.endsWith("T00:00") &&
      finish != null && finish.timeZone == begin.timeZone && finish.local.endsWith("T00:00")
    val allDay = begin.date || outlookAllDay
    val timeZone = begin.timeZone
    val start = if (allDay) begin.local.take(10) else begin.local
    val end = if (allDay) {
      val first = Zones.dayOf(start)
      Zones.isoDay(maxOf(if (finish != null) Zones.dayOf(finish.local) else first - Math.floorDiv(-(duration ?: 1440), 1440L), first + 1))
    } else {
      val at = when {
        finish == null -> Zones.wallText(Zones.wallMinutes(start) + maxOf(duration ?: 0, 0))
        finish.date -> "${finish.local}T00:00"
        else -> inZone(finish, timeZone)
      }
      maxOf(at, start)
    }

    val recurrenceId = c.prop("RECURRENCE-ID")
    val replaces = recurrenceId?.let { zones.time(it.value, it.params) }
    if (recurrenceId != null && replaces == null) {
      note("changes one time of a series, but which one can't be read; it is left out")
      return null
    }
    if (!recurrenceId?.params?.get("RANGE").isNullOrEmpty()) note("changes a series from some time on, which is not supported; only that one time is changed")

    var rrule: String? = null
    val rules = if (replaces != null) emptyList() else c.all("RRULE")
    if (rules.isNotEmpty()) {
      val rule = Recurrence.parse(rules[0].value)
      if (rule != null) rrule = Recurrence.format(Recurrence.local(rule, if (allDay) null else timeZone))
      else note("repeats in a way that is not supported (${Recurrence.problem(rules[0].value)}); only the first time is read")
      if (rules.size > 1) note("has more than one rule for repeating; only the first is read")
    }
    if (c.prop("RDATE") != null) note("has extra dates (RDATE), which are not supported; they are left out")
    if (c.prop("EXRULE") != null) note("has a rule for exceptions (EXRULE), which is not supported")

    val exdates = HashSet<String>()
    if (rrule != null) for (p in c.all("EXDATE")) for (v in p.value.splitToSequence(',').take(MAX_EXDATES)) {
      val w = zones.time(v, p.params)
      if (w != null && exdates.size < MAX_EXDATES) exdates += asStartOf(w, allDay, start, timeZone)
    }

    val attendees = ArrayList<Attendee>()
    val seen = HashSet<String>()
    for (p in c.all("ATTENDEE")) {
      val who = mailbox(p) ?: continue
      if (!seen.add(who.email.lowercase()) || attendees.size >= MAX_ATTENDEES) continue
      attendees += Attendee(who.name, who.email, when (p.params["PARTSTAT"]?.uppercase()) {
        "ACCEPTED" -> Response.ACCEPTED
        "TENTATIVE" -> Response.TENTATIVE
        "DECLINED" -> Response.DECLINED
        else -> Response.NEEDS_ACTION
      })
    }
    if (seen.size > MAX_ATTENDEES) note("has more than $MAX_ATTENDEES attendees; the rest is left out")

    val status = c.value("STATUS").uppercase()
    val url = listOf("URL", "X-GOOGLE-CONFERENCE", "X-MICROSOFT-SKYPETEAMSMEETINGURL").map(c::value).firstOrNull { it.length <= 2000 && WEB_LINK.matches(it) }
    return Read(
      Event(
        uid = clean(unescape(c.value("UID")), 1000).ifEmpty { madeUpUid("$start\n$end\n$title\n${c.value("LOCATION")}") },
        title = clean(title, MAX_TITLE, long("title")),
        location = clean(unescape(c.value("LOCATION")), MAX_LOCATION, long("location")),
        notes = clean(unescape(c.value("DESCRIPTION")), MAX_NOTES, long("description")),
        url = url.orEmpty(),
        allDay = allDay, start = start, end = end, timeZone = timeZone,
        rrule = rrule, exdates = exdates.sorted(),
        alerts = readAlerts(c, note),
        status = if (method == "CANCEL" || status == "CANCELLED") EventStatus.CANCELLED else if (status == "TENTATIVE") EventStatus.TENTATIVE else EventStatus.CONFIRMED,
        busy = c.value("TRANSP").uppercase() != "TRANSPARENT" && c.value("X-MICROSOFT-CDO-BUSYSTATUS").uppercase() != "FREE",
        organizer = c.prop("ORGANIZER")?.let(::mailbox),
        attendees = attendees,
        sequence = c.value("SEQUENCE").takeIf(SEQUENCE::matches)?.toInt() ?: 0,
      ),
      replaces,
    )
  }

  private val OTHER_NAMES = mapOf("VTODO" to "task", "VJOURNAL" to "journal note", "VFREEBUSY" to "free/busy list")
  private val METHOD = Regex("[A-Z-]{1,20}")

  /**
   * Reads an .ics text. Never throws: a file that is too big or no calendar gives no events and a note that says so.
   * [timeZone] is for times without one ("floating"), unless the file names one; beyond [maxEvents] a note says what is
   * left out.
   */
  fun parse(text: String, timeZone: String = "UTC", maxEvents: Int = MAX_EVENTS): ParsedIcs {
    val notes = LinkedHashSet<String>()
    val note = { s: String -> if (notes.size < MAX_REPORTED) notes += s }
    fun nothing(why: String) = ParsedIcs("PUBLISH", emptyList(), listOf(why))
    if (tooBig(text)) return nothing("The file is larger than 1 MB")
    val tree = readTree(text)
    if (tree.calendars.isEmpty()) return nothing("This is not a calendar file")
    val named = tree.calendars.map { it.value("METHOD").uppercase() }.firstOrNull(METHOD::matches)
    val max = minOf(maxEvents, MAX_EVENTS)
    val budget = Budget()
    val read = ArrayList<Read>()
    var total = 0
    for (calendar in tree.calendars) {
      val method = calendar.value("METHOD").uppercase()
      val own = namedZone(calendar.value("X-WR-TIMEZONE"))
      val zones = FileZones(calendar, own ?: timeZone, budget) { note(it) }
      for (c in calendar.children) {
        if (c.name != "VEVENT" || ++total > max) continue
        val one = readEvent(c, zones, method) { note(it) } ?: continue
        val e = one.event
        // Google writes single events in UTC and the calendar's zone next to them.
        read += if (own != null && e.timeZone == "UTC" && !e.allDay && e.rrule == null && one.replaces == null) {
          Read(e.copy(start = inZone(When(false, e.start, "UTC"), own), end = inZone(When(false, e.end, "UTC"), own), timeZone = own), null)
        } else one
      }
    }

    val series = read.filter { it.replaces == null }.associate { it.event.uid to it.event }
    // The newest version of each event, where the first one stood.
    val events = LinkedHashMap<Pair<String?, String>, Event>()
    var older = 0
    for (one in read) {
      val whole = series[one.event.uid] ?: one.event
      val event = one.event.copy(originalStart = one.replaces?.let { asStartOf(it, whole.allDay, whole.start, whole.timeZone) })
      val key = event.originalStart to event.uid
      val known = events[key]
      if (known != null) older++
      if (known == null || event.sequence >= known.sequence) events[key] = event
    }
    // Some programs exclude the time that another event of the file replaces.
    val replaced = events.values.filter { it.originalStart != null }.groupBy({ it.uid }, { it.originalStart })
    val result = events.values.map { e -> replaced[e.uid]?.toSet()?.takeIf { e.exdates.isNotEmpty() }?.let { gone -> e.copy(exdates = e.exdates.filterNot { it in gone }) } ?: e }

    if (total > max) note("The file has $total events; only the first $max are read")
    if (older > 0) note("$older older ${if (older == 1) "version" else "versions"} of events in the file left out")
    for ((name, count) in tree.other) OTHER_NAMES[name]?.let { note("$count $it${if (count == 1) "" else "s"} left out: only events are read") }
    if (tree.truncated) note("The file ends in the middle; something may be missing")
    return ParsedIcs(named ?: "PUBLISH", result, notes.toList())
  }
}
