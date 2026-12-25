package app.coco.birthday.ui

import app.coco.birthday.data.ANNIVERSARY
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.DEATH
import app.coco.birthday.data.EventDto
import app.coco.birthday.data.PersonDto
import app.coco.birthday.data.ReminderTimes
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.Lang
import app.coco.core.items.TextFold
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

// How people, dates and ages read: the same words as on the web (workers/birthday/src/web/text.ts).

/** Keeps a number with its unit and a dot with what it follows, when a large font wraps the line. */
private fun together(words: String) = words.replace(' ', '\u00A0')

private const val DOT = "\u00A0· "

fun plural(n: Int, one: String) = together("$n $one${if (n == 1) "" else "s"}")

fun whenText(daysAway: Int): String = when {
  daysAway == 0 -> "Today"
  daysAway == 1 -> "Tomorrow"
  daysAway < 31 -> "In ${plural(daysAway, "day")}"
  else -> "In ${plural((daysAway / 30.4).roundToInt(), "month")}"
}

fun kindName(e: EventDto): String = when (e.kind) {
  BIRTHDAY -> "Birthday"
  ANNIVERSARY -> "Anniversary"
  DEATH -> "Passed away"
  else -> e.label
}

val EventDto.cal: Calendar get() = Calendar.of(calendar)

val Calendar.other: Calendar get() = if (this == Calendar.Jalali) Calendar.Gregorian else Calendar.Jalali

/** [date] of [calendar] in that calendar and the other one beside it: "14 July · 23 Tir". */
private fun bothCalendars(calendar: Calendar, date: CalDate, year: Boolean = false) =
  together(Cal.format(calendar, date, year = year)) + DOT + together(Cal.format(calendar.other, Cal.convert(date, calendar, calendar.other), year = year))

/** The date the event next falls on, its own calendar first. */
fun dateText(e: EventDto): String {
  val own = e.nextDate?.let(CalDate::parseIso) ?: return together("${e.day} ${Cal.monthName(e.cal, e.month)}")
  return bothCalendars(e.cal, own)
}

/** "Turns 36" or "12 years", when the first year is known. */
fun ageText(e: EventDto): String? = e.turning?.let { if (e.kind == BIRTHDAY) together("Turns $it") else plural(it, "year") }

/** "Birthday · turns 36". */
fun describe(e: EventDto): String = listOfNotNull(kindName(e), ageText(e)?.replace("Turns", "turns")).joinToString(DOT)

/** "Turns 34 on Friday" this week, "Turns 34, on a Friday" later; on the day itself only the age, as the day is said beside it. */
fun dayAndAge(e: EventDto): String? {
  val age = ageText(e)
  val next = e.next
  if (e.daysAway == 0 || next == null) return age
  val weekday = LocalDate.parse(next).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
  val near = e.daysAway < 7
  val day = if (near) "on $weekday" else "on a $weekday"
  return if (age == null) day.replaceFirstChar(Char::uppercase) else if (near) "$age $day" else "$age, $day"
}

/** The day it all began: "Born 27 December 1995 · 6 Dey 1374". */
fun beganText(e: EventDto): String? {
  val year = e.year ?: return null
  return "${if (e.kind == BIRTHDAY) "Born" else "Since"} ${bothCalendars(e.cal, Cal.occurrenceIn(e.cal, year, e.month, e.day), year = true)}"
}

/** How many days ahead starred people are announced. */
fun daysAheadText(days: Int) = if (days == 0) "Only on the day" else "${plural(days, "day")} before"

fun hourText(hour: Int) = "%02d:00".format(Locale.ROOT, hour)

/** "08:00", "08:00 and 18:00", "08:00, 12:00 and 18:00". */
private fun listText(items: List<String>) = if (items.size < 2) items.joinToString("") else "${items.dropLast(1).joinToString(", ")} and ${items.last()}"

/** When a person is announced. */
fun reminderText(starred: Boolean, s: ReminderTimes): String {
  val ahead = if (starred && s.daysBefore > 0) "${plural(s.daysBefore, "day")} before and on" else "On"
  return "$ahead the day, at ${listText(s.notifyHours.map(::hourText))}."
}

/** The block of the list a date is in, by how soon it is. */
fun soonText(days: Int): String = when {
  days == 0 -> "Today"
  days <= 7 -> "Next 7 days"
  days <= 30 -> "Next 30 days"
  else -> "Later"
}

/** The planned presents to show with a date, a line each: presents are for birthdays and anniversaries. */
fun presentLines(p: PersonDto, e: EventDto): List<String> = if (e.kind == BIRTHDAY || e.kind == ANNIVERSARY) p.presents.map { "Present: $it" } else emptyList()

/** One row of the list: a date and whose it is. */
data class PersonDate(val person: PersonDto, val event: EventDto) {
  /** No one has the same date twice. */
  val key get() = with(event) { "${person.id}|$kind|$label|$calendar|$month-$day" }
}

/** Every date of these people that [query] leaves, the soonest first. */
fun datesOf(people: List<PersonDto>, query: String): List<PersonDate> =
  people.flatMap { p -> p.events.map { PersonDate(p, it) } }.filter { matches(it, query) }
    .sortedWith(compareBy({ it.event.daysAway }, { it.person.name.lowercase() }))

/** Every word of [query] is in the name, the notes, the planned presents or the date as shown, its Shamsi month in Persian too. */
fun matches(date: PersonDate, query: String): Boolean {
  val words = TextFold.normalize(query).split(' ').filter { it.isNotEmpty() }
  if (words.isEmpty()) return true
  val (p, e) = date
  val persian = e.nextDate?.let(CalDate::parseIso)?.let { Cal.monthName(Calendar.Jalali, Cal.convert(it, e.cal, Calendar.Jalali).m, Lang.Fa) }
  val text = TextFold.normalize((listOfNotNull(p.name, p.notes, describe(e), dateText(e), persian) + p.presents).joinToString(" "))
  return words.all { it in text }
}
