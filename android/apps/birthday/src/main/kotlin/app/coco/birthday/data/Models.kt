package app.coco.birthday.data

import kotlinx.serialization.Serializable

const val BIRTHDAY = "birthday"
const val ANNIVERSARY = "anniversary"
/** The day someone passed away. */
const val DEATH = "death"
const val OTHER = "other"

/**
 * One date of a person (docs/birthday/API.md). [month], [day] and [year] are in [calendar] ("gregorian" or "jalali").
 * `next` (Gregorian), `nextDate` (in [calendar]), `daysAway` and `turning` are filled in by the server.
 */
@Serializable
data class EventDto(
  val kind: String,
  val label: String = "",
  val calendar: String = "gregorian",
  val month: Int,
  val day: Int,
  val year: Int? = null,
  val next: String? = null,
  val nextDate: String? = null,
  val daysAway: Int = 0,
  val turning: Int? = null,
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

@Serializable data class PeopleResponse(val today: String, val people: List<PersonDto>)

@Serializable data class SettingsDto(val timeZone: String, val notifyHours: List<Int>, val daysBefore: Int)

@Serializable data class ImportRequest(val people: List<PersonDto>)

@Serializable data class ImportResult(val created: Int, val skipped: Int)

/** The soonest date of a person: the server puts it first (everyone has at least one). */
val PersonDto.soonest: EventDto get() = events.first()
