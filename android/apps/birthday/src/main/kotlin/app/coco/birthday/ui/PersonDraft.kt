package app.coco.birthday.ui

import app.coco.birthday.data.ANNIVERSARY
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.ContactInfo
import app.coco.birthday.data.Contacts
import app.coco.birthday.data.EventDto
import app.coco.birthday.data.OTHER
import app.coco.birthday.data.PersonDto
import app.coco.core.calendar.Calendar
import app.coco.core.ui.PickedDate
import kotlinx.serialization.Serializable

/** The longest name of a date the server takes. */
const val MAX_LABEL = 60

/** One date in the form: its kind, its label (for "other") and the day, which is missing until chosen. [key] tells the dates of a form apart. */
@Serializable
data class DateDraft(
  val key: Int,
  val kind: String = BIRTHDAY,
  val label: String = "",
  val calendar: String = Calendar.Gregorian.id,
  val month: Int? = null,
  val day: Int? = null,
  val year: Int? = null,
) {
  val picked: PickedDate? get() = if (month == null || day == null) null else PickedDate(Calendar.of(calendar), month, day, year)

  fun with(d: PickedDate) = copy(calendar = d.calendar.id, month = d.month, day = d.day, year = d.year)
}

/** The fields [PersonDraft.missing] names. */
const val NAME = "name"
fun labelOf(d: DateDraft) = "label ${d.key}"
fun dayOf(d: DateDraft) = "day ${d.key}"

/** What the form of a person holds. */
@Serializable
data class PersonDraft(
  val name: String = "",
  val starred: Boolean = false,
  val contactKey: String? = null,
  val notes: String = "",
  /** Not in the form (they are planned on the person's page), kept when it is saved. */
  val presents: List<String> = emptyList(),
  val dates: List<DateDraft> = listOf(DateDraft(0)),
) {
  /** One more date; most often it is the anniversary. */
  fun withAnother() = copy(dates = dates + DateDraft(dates.maxOf { it.key } + 1, ANNIVERSARY))

  /** The name of a phone contact, and its dates if it has any. */
  fun from(c: ContactInfo): PersonDraft {
    val person = Contacts.toPerson(c)
    return copy(name = person.name, contactKey = c.key, dates = if (person.events.isEmpty()) dates else drafts(person.events))
  }

  /** What still has to be said, by field from top to bottom, with the words for it. */
  fun missing(): Map<String, String> = buildMap {
    if (name.isBlank()) put(NAME, "Give the person a name.")
    for (d in dates) {
      if (d.kind == OTHER && d.label.isBlank()) put(labelOf(d), "Say what this date is.")
      if (d.picked == null) put(dayOf(d), "Choose a date.")
    }
  }

  /** The person as the server takes it, or null while something is [missing]. */
  fun toDto(id: String?): PersonDto? = if (missing().isNotEmpty()) null else PersonDto(
    id = id, name = name.trim(), starred = starred, contactKey = contactKey, notes = notes, presents = presents,
    events = dates.map { EventDto(it.kind, if (it.kind == OTHER) it.label.trim() else "", it.calendar, it.month!!, it.day!!, it.year) },
  )

  companion object {
    fun of(p: PersonDto) = PersonDraft(p.name, p.starred, p.contactKey, p.notes, p.presents, drafts(p.events))

    private fun drafts(events: List<EventDto>) = events.mapIndexed { i, e -> DateDraft(i, e.kind, e.label, e.calendar, e.month, e.day, e.year) }
  }
}
