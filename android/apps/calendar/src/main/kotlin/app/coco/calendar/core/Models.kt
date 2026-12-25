package app.coco.calendar.core

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import app.coco.core.calendar.Calendar
import app.coco.core.calendar.EventTime
import app.coco.core.calendar.Recurrence
import app.coco.core.calendar.Zones
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The rows the server and the phones exchange (docs/calendar/API.md "Data"). Every field has a default, so a row with a
// field missing still reads.

@Serializable
enum class CalendarKind {
  @SerialName("own") OWN,

  /** A copy of a Google or Outlook calendar: read only. */
  @SerialName("external") EXTERNAL,

  /** From Coco Birthday: read only. */
  @SerialName("birthdays") BIRTHDAYS,

  /** The doses of Coco Pills: read only. That app decides how they ring (`AppReminders`), so they have no alerts here. */
  @SerialName("pills") PILLS,
}

/** A reminder [before] minutes before the start; for an all-day event before 00:00 of its first day (-540 is 09:00 that day). */
@Serializable
data class Alert(
  val before: Int,
  val style: AlarmStyle = AlarmStyle.NOTIFICATION,
  val snoozeMin: Int = 10,
  val nagEveryMin: Int = 10,
  val nagMax: Int = 6,
) {
  /** How it rings, as the shared alarm engine has it. */
  val rule get() = AlarmRule(style, snoozeMin, nagEveryMin, nagMax)

  companion object {
    val BEFORE = -1440..40320
    const val MAX_PER_EVENT = 10
  }
}

/** A calendar. Named so because `Calendar` is Gregorian or Shamsi (core:calendar). */
@Serializable
data class EventCalendar(
  val id: String,
  val name: String = "",
  val color: String = "#d93025",
  val kind: CalendarKind = CalendarKind.OWN,
  /** Shown, and its alerts ring. */
  val visible: Boolean = true,
  val accountId: Long? = null,
  val accountEmail: String? = null,
  /** `google` or `microsoft`, for an external one. */
  val provider: String? = null,
  /** Why an external calendar could not be refreshed. */
  val error: String? = null,
  /** Where new events go: exactly one own calendar. */
  val isDefault: Boolean = false,
  /** For timed events without alerts of their own. */
  val alerts: List<Alert> = emptyList(),
  /** For all-day events without alerts of their own. */
  val allDayAlerts: List<Alert> = emptyList(),
  val position: Int = 0,
  val updatedAt: Long = 0,
) {
  /** Its events can be changed here. */
  val isOwn get() = kind == CalendarKind.OWN
}

@Serializable
enum class EventStatus {
  @SerialName("confirmed") CONFIRMED,
  @SerialName("tentative") TENTATIVE,
  @SerialName("cancelled") CANCELLED,
}

/** An answer to an invitation. */
@Serializable
enum class Response {
  @SerialName("accepted") ACCEPTED,
  @SerialName("tentative") TENTATIVE,
  @SerialName("declined") DECLINED,
  @SerialName("needs-action") NEEDS_ACTION,
}

@Serializable
data class Organizer(val name: String = "", val email: String = "")

@Serializable
data class Attendee(val name: String = "", val email: String = "", val status: Response = Response.NEEDS_ACTION, val self: Boolean = false)

/** Whose date a birthday event is. [calendar] is where [month], [day] and [year] are counted (`gregorian`, `jalali`). */
@Serializable
data class Person(
  /** `birthday`, `anniversary`, `death` or `other` (then [label] says what). */
  val kind: String = "birthday",
  val label: String = "",
  val calendar: String = "gregorian",
  val month: Int,
  val day: Int,
  val year: Int? = null,
)

@Serializable
enum class EventKind {
  @SerialName("event") EVENT,

  /** One moment ([Event.end] is its start) that rings until it is done. Always with alerts of its own. */
  @SerialName("reminder") REMINDER,
}

/** An event, a repeating series, or (with [seriesId], in an own calendar) the row that replaces one occurrence of a series. */
@Serializable
data class Event(
  /** Empty only for what the server read from an .ics file. */
  val id: String = "",
  val calendarId: String = "",
  val kind: EventKind = EventKind.EVENT,
  /** iCalendar's UID, the same in every copy of the event. */
  val uid: String = "",
  val title: String = "",
  val location: String = "",
  val notes: String = "",
  val url: String = "",
  val allDay: Boolean = false,
  /** All-day: `YYYY-MM-DD`, [end] exclusive. Else wall-clock time in [timeZone], `YYYY-MM-DDTHH:MM`. */
  val start: String = "",
  val end: String = "",
  val timeZone: String = "UTC",
  /** Null: the calendar's. */
  val color: String? = null,
  val rrule: String? = null,
  /** Starts of the occurrences that are gone. */
  val exdates: List<String> = emptyList(),
  val seriesId: String? = null,
  /** The start, in the series' form and zone, of the occurrence this row replaces. */
  val originalStart: String? = null,
  /** Null: the calendar's; empty: none. */
  val alerts: List<Alert>? = null,
  val status: EventStatus = EventStatus.CONFIRMED,
  val busy: Boolean = true,
  val organizer: Organizer? = null,
  val attendees: List<Attendee> = emptyList(),
  /** The user's own answer; null when it is no invitation. */
  val response: Response? = null,
  val sequence: Int = 0,
  /** An external event's page at its provider. */
  val link: String? = null,
  val person: Person? = null,
  /** When a reminder was done; a repeating one is done one occurrence at a time. */
  val doneAt: Long? = null,
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
) {
  val time get() = EventTime(start, end, allDay, timeZone)
  val repeats get() = rrule != null
  val isReminder get() = kind == EventKind.REMINDER
  val isDone get() = doneAt != null

  /** What makes two copies the same event. */
  val identity get() = uid.ifEmpty { id }

  /** Why the server would refuse it, or null when it is fine. */
  fun problem(): String? = when {
    title.length > 500 -> "The title is too long"
    location.length > 1000 -> "The place is too long"
    notes.length > 20_000 -> "The notes are too long"
    url.length > 2000 -> "The link is too long"
    exdates.size > 2000 -> "Too many of its occurrences were deleted"
    attendees.size > 200 -> "There are too many people"
    !(if (allDay) DATE else LOCAL_TIME).matches(start) || !(if (allDay) DATE else LOCAL_TIME).matches(end) -> "The date is not valid"
    !allDay && !Zones.isTimeZone(timeZone) -> "Unknown time zone: $timeZone"
    isReminder && (allDay || end != start) -> "A reminder is one moment"
    isDone && (!isReminder || repeats) -> "This can't be done"
    allDay && end <= start || end < start -> "It ends before it starts"
    rrule != null && Recurrence.problem(rrule) != null -> "It can't repeat like this: ${Recurrence.problem(rrule)}"
    else -> alerts?.let(::alertsProblem)
  }

  companion object {
    /** What a reminder has when nothing else is chosen: at its time, again every 10 minutes until it is answered. */
    val REMINDER_ALERTS = listOf(Alert(0, AlarmStyle.NAG))

    private val DATE = Regex("""\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])""")
    private val LOCAL_TIME = Regex(DATE.pattern + """T([01]\d|2[0-3]):[0-5]\d""")
  }
}

/** Why the server would refuse this name of a calendar, or null. */
fun calendarNameProblem(name: String): String? = when {
  name.isBlank() -> "Give the calendar a name"
  name.trim().length > 100 -> "A calendar's name can have at most 100 characters"
  else -> null
}

/** Why the server would refuse these alerts, or null. */
fun alertsProblem(alerts: List<Alert>): String? = when {
  alerts.size > Alert.MAX_PER_EVENT -> "At most ${Alert.MAX_PER_EVENT} alerts"
  alerts.any { it.before !in Alert.BEFORE } -> "An alert can be at most four weeks before"
  alerts.any { it.snoozeMin !in AlarmRule.SNOOZE_MIN || it.nagEveryMin !in AlarmRule.NAG_EVERY_MIN || it.nagMax !in AlarmRule.NAG_MAX } -> "The snooze or repeat time is out of range"
  else -> null
}

/** The user's own alerts for an external or birthday event (its whole series); null [alerts] takes them back. */
@Serializable
data class EventAlerts(val key: String, val alerts: List<Alert>? = null, val updatedAt: Long = 0)

/** The [EventAlerts.key] of an event. */
val Event.alertsKey get() = "$calendarId:${seriesId ?: id}"

@Serializable
enum class WeekStart {
  @SerialName("monday") MONDAY,
  @SerialName("saturday") SATURDAY,
  @SerialName("sunday") SUNDAY;

  /** Monday = 0 … Sunday = 6, as core:calendar's `Cal` counts. */
  val day get() = when (this) {
    MONDAY -> 0
    SATURDAY -> 5
    SUNDAY -> 6
  }
}

@Serializable
data class CalendarSettings(val timeZone: String = "UTC", val weekStart: WeekStart = WeekStart.MONDAY)

/** The calendar a person's date is counted in. */
val Person.dateCalendar get() = Calendar.of(calendar)
