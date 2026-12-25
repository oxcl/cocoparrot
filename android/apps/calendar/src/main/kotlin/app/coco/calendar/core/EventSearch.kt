package app.coco.calendar.core

import app.coco.core.items.TextFold

/** Search over titles, places, notes and people, folded like every Coco search. Visible calendars only. */
object EventSearch {
  fun search(agenda: Agenda, query: String, now: Long): List<Occurrence> {
    val terms = TextFold.normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return emptyList()
    val snap = agenda.snapshot
    return snap.events.values.asSequence()
      .filter { it.status != EventStatus.CANCELLED && snap.calendar(it.calendarId)?.visible == true }
      .filter { TextFold.matches(terms, TextFold.normalize(text(it))) }
      .mapNotNull { agenda.find(it.id, null, now) }
      .distinctBy { it.event.identity to it.startAt }
      .sortedWith(compareBy({ it.startAt }, { it.title }))
      .toList()
  }

  private fun text(e: Event) = buildString {
    append(e.title).append('\n').append(e.location).append('\n').append(e.notes)
    e.organizer?.let { append('\n').append(it.name).append(' ').append(it.email) }
    e.attendees.forEach { append('\n').append(it.name).append(' ').append(it.email) }
  }
}
