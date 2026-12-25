package app.coco.birthday.data

import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

const val BIRTHDAY = "birthday"
const val ANNIVERSARY = "anniversary"
/** The day someone passed away. */
const val DEATH = "death"
const val OTHER = "other"

/**
 * One date of a person (docs/birthday/API.md). [month], [day] and [year] are in [calendar] ("gregorian" or "jalali").
 * The rest is worked out for today by [comingUp] and never stored: when it next falls, as a Gregorian date and in
 * [calendar], how far away that is and how many years it makes.
 */
@Serializable
data class EventDto(
  val kind: String,
  val label: String = "",
  val calendar: String = "gregorian",
  val month: Int,
  val day: Int,
  val year: Int? = null,
  @Transient val next: String? = null,
  @Transient val nextDate: String? = null,
  @Transient val daysAway: Int = 0,
  @Transient val turning: Int? = null,
)

@Serializable
data class PersonDto(
  val id: String? = null,
  val name: String,
  val starred: Boolean = false,
  /** Android's lookup key of the linked phone contact. */
  val contactKey: String? = null,
  val notes: String = "",
  /** What the user plans to give them. */
  val presents: List<String> = emptyList(),
  val events: List<EventDto>,
)

/** When to be reminded: [notifyHours] on the day, for starred people [daysBefore] days ahead too. */
@Serializable data class ReminderTimes(val notifyHours: List<Int> = listOf(9), val daysBefore: Int = 3)

/** The same as the server has it; [timeZone] is what its "today" goes by. */
@Serializable data class SettingsDto(val timeZone: String, val notifyHours: List<Int>? = null, val daysBefore: Int? = null)

/** One person added or changed on this phone, or [deleted] (then without [person]). [known]: the server had them already. */
@Serializable data class Change(val id: String, val updatedAt: Long, val known: Boolean, val deleted: Boolean, val person: PersonDto?)

@Serializable data class SyncRequest(val changes: List<Change>, val settings: SettingsDto)

@Serializable data class SyncedPerson(
  val id: String, val name: String, val starred: Boolean, val contactKey: String?, val notes: String, val presents: List<String>, val events: List<EventDto>, val updatedAt: Long,
) {
  val person get() = PersonDto(id, name, starred, contactKey, notes, presents, events)
}

@Serializable data class SyncResponse(val people: List<SyncedPerson>, val settings: ReminderTimes)

@Serializable data class ImportResult(val created: Int, val skipped: Int)

/** Each date with when it next comes round, seen from [today]; the soonest first. */
fun PersonDto.comingUp(today: CalDate): PersonDto = copy(
  events = events.map { e ->
    val cal = Calendar.of(e.calendar)
    val occurrence = Cal.nextOccurrence(cal, e.month, e.day, today)
    e.copy(
      next = Cal.fromDayNumber(Calendar.Gregorian, occurrence.dayNumber).iso(),
      nextDate = occurrence.date.iso(),
      daysAway = Cal.daysUntil(today, occurrence.dayNumber).toInt(),
      // Someone who passed away has no age any more.
      turning = e.year?.let { occurrence.date.y - it }?.takeIf { it > 0 && !(e.kind == BIRTHDAY && events.any { o -> o.kind == DEATH }) },
    )
  }.sortedBy { it.daysAway },
)

/** The soonest date of a person (everyone has at least one). */
val PersonDto.soonest: EventDto get() = events.first()
