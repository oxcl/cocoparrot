package app.coco.calendar.core

/** Everything on this phone at one moment. Immutable; a new one after every change. */
class Snapshot(
  /** False until the database has been read. */
  val loaded: Boolean = false,
  /** In the order to show them: own, then the others; each by position. */
  val calendars: List<EventCalendar> = emptyList(),
  /** Every row by id: events, series and replacing rows. */
  val events: Map<String, Event> = emptyMap(),
  /** Own alerts on external and birthday events, by [Event.alertsKey]. */
  val ownAlerts: Map<String, EventAlerts> = emptyMap(),
  /** What the person chose for the month, by [Event.markKey]. */
  val marks: Map<String, EventMark> = emptyMap(),
  val settings: CalendarSettings = CalendarSettings(),
  /**
   * Since when the alerts of a calendar, an event (by id) or own alerts (by key) are as they are now: one whose time had
   * passed by then does not ring. Only on this phone.
   */
  val alertsSince: Map<String, Long> = emptyMap(),
) {
  private val byId = calendars.associateBy { it.id }

  fun calendar(id: String): EventCalendar? = byId[id]
  fun event(id: String): Event? = events[id]
  val defaultCalendar: EventCalendar? get() = calendars.firstOrNull { it.isOwn && it.isDefault } ?: calendars.firstOrNull { it.isOwn }

  /** Can the event itself be changed here? External and birthday events only take own alerts. */
  fun canEdit(event: Event): Boolean = calendar(event.calendarId)?.isOwn == true

  /** The row takes the place of an occurrence of one of our own series (an external event's `seriesId` is only a label). */
  fun isReplacing(event: Event): Boolean = event.seriesId != null && canEdit(event)

  /** The rows that replace occurrences of a series of our own. */
  fun replacing(seriesId: String): List<Event> = events.values.filter { it.seriesId == seriesId && isReplacing(it) }

  /** The alerts an event has, as set (docs/calendar/API.md "Which alerts an event has"); whether they ring is [ringing]. */
  fun alertsOf(event: Event): List<Alert> {
    val calendar = calendar(event.calendarId) ?: return emptyList()
    if (calendar.kind == CalendarKind.PILLS) return emptyList()
    if (!calendar.isOwn) ownAlerts[event.alertsKey]?.alerts?.let { return it }
    return event.alerts ?: if (event.allDay) calendar.allDayAlerts else calendar.alerts
  }

  /** How an event looks in the month; null when it isn't there. */
  fun markOf(event: Event): Mark? {
    val calendar = calendar(event.calendarId) ?: return null
    if (event.response == Response.DECLINED) return null
    val chosen = marks[event.markKey]
    return when (chosen?.icon) {
      null -> Mark.automatic(event, calendar)
      MarkIcon.NONE -> null
      else -> Mark(chosen.icon, chosen.label)
    }
  }

  /** What a copy of [event] in another calendar starts with, so that it looks the same. */
  fun markToCopy(event: Event): EventMark? = marks[event.markKey] ?: markOf(event)?.let { EventMark(event.markKey, it.icon, it.label) }

  /** Birthdays are reminded of also while their calendar is hidden: Coco Birthday relies on it, and hiding is about the views. */
  fun canRing(event: Event) = calendar(event.calendarId)?.let { it.visible || it.kind == CalendarKind.BIRTHDAYS } == true

  /** [alertsOf], without those that stay silent: a hidden calendar, a cancelled event, a declined invitation, a reminder that is done. */
  fun ringing(event: Event): List<Alert> =
    if (!canRing(event) || event.status == EventStatus.CANCELLED || event.response == Response.DECLINED || event.isDone) emptyList() else alertsOf(event)

  /** An alert of [event] whose time was before this does not ring. */
  fun silentBefore(event: Event): Long =
    maxOf(event.createdAt, alertsSince[event.calendarId] ?: 0, alertsSince[event.id] ?: 0, alertsSince[event.alertsKey] ?: 0)
}
