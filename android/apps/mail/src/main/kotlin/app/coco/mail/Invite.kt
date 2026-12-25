package app.coco.mail

import app.coco.core.calendar.Cal
import app.coco.core.calendar.Calendar
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

/** The calendar file of a mail as the server read it: docs/mail/API.md "Calendar invitations". */
@Serializable
data class Invite(
  val method: String = "PUBLISH",
  val events: List<InviteEvent> = emptyList(),
  val notes: List<String> = emptyList(),
  val canRespond: Boolean = false,
  /** How many events the file has beyond [events]. */
  val more: Int = 0,
) {
  /** The answer given, "accepted", "tentative" or "declined"; null before that. */
  val response: String? get() = events.firstNotNullOfOrNull { it.response }

  fun answered(response: String): Invite = copy(events = events.map { it.copy(response = response) })
}

@Serializable
data class InviteEvent(
  val uid: String = "",
  val title: String = "",
  val location: String = "",
  val url: String = "",
  val allDay: Boolean = false,
  /** Moments (epoch ms); the end is exclusive. All-day events: midnight UTC of their dates. */
  val startAt: Long = 0,
  val endAt: Long = 0,
  val repeats: Boolean = false,
  val repeatText: String? = null,
  val organizer: InvitePerson? = null,
  val attendees: List<InviteGuest> = emptyList(),
  /** Where it already is, for this user. */
  val calendar: InviteCalendar? = null,
  val eventId: String? = null,
  val response: String? = null,
  val outdated: Boolean = false,
)

@Serializable data class InvitePerson(val name: String = "", val email: String = "")

@Serializable data class InviteGuest(val name: String = "", val email: String = "", val status: String = "", val self: Boolean = false)

/** [external]: a Google or Outlook calendar, which its provider keeps up to date. */
@Serializable data class InviteCalendar(val name: String = "", val external: Boolean = false)

/** The answers, in the order of their buttons. */
val INVITE_ANSWERS = listOf("accepted" to "Yes", "tentative" to "Maybe", "declined" to "No")

/** What the card offers with these permissions: the answers, or one button that adds, updates or removes. */
sealed interface InviteAction {
  data object Respond : InviteAction
  data class Import(val label: String) : InviteAction
}

fun Invite.action(scopes: Collection<String>): InviteAction? {
  if (canRespond && "send" in scopes) return InviteAction.Respond
  if ("organize" !in scopes) return null
  val ours = events.filter { it.calendar?.external != true }
  val all = events.size + more
  return when {
    method == "CANCEL" -> if (ours.any { it.eventId != null }) InviteAction.Import("Remove from calendar") else null
    method !in setOf("PUBLISH", "REQUEST", "ADD") -> null
    ours.any { it.eventId == null } -> InviteAction.Import(if (all > 1) "Add all $all events to calendar" else "Add to calendar")
    ours.any { it.outdated } -> InviteAction.Import("Update")
    else -> null
  }
}

fun Invite.heading(): String = when (method) {
  "REQUEST" -> "Invitation"
  "CANCEL" -> "Cancelled"
  "REPLY" -> "Answer to an invitation"
  "COUNTER" -> "Another time proposed"
  else -> if (events.size + more > 1) "Events" else "Event"
}

/** When it is, a line per fact: the day (or first and last) in both calendars, [calendar] first, and the time in [zone]. */
fun InviteEvent.whenLines(calendar: Calendar, zone: ZoneId = ZoneId.systemDefault(), use24Hour: Boolean = true, locale: Locale = Locale.getDefault()): List<String> {
  val shown = if (allDay) ZoneOffset.UTC else zone // an all-day event is on its dates everywhere
  fun day(at: Long): String {
    val t = Instant.ofEpochMilli(at).atZone(shown)
    val gregorian = DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(t)
    val shamsi = Cal.format(Calendar.Jalali, Cal.fromDayNumber(Calendar.Jalali, t.toLocalDate().toEpochDay()), year = true)
    return DateTimeFormatter.ofPattern("EEE", locale).format(t) + ", " + if (calendar == Calendar.Jalali) "$shamsi · $gregorian" else "$gregorian · $shamsi"
  }
  fun time(at: Long) = DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale).format(Instant.ofEpochMilli(at).atZone(shown))
  val first = day(startAt)
  val last = day(if (allDay) maxOf(startAt, endAt - 86_400_000) else endAt)
  return when {
    allDay -> if (first == last) listOf(first, "All day") else listOf("$first –", last, "All day")
    startAt == endAt -> listOf(first, time(startAt))
    first == last -> listOf(first, "${time(startAt)} – ${time(endAt)}")
    else -> listOf(first, "${time(startAt)} –", last, time(endAt))
  }
}

private fun nameAndAddress(name: String, email: String) = if (name.isBlank()) email else "$name <$email>"

fun InvitePerson.text(): String = nameAndAddress(name, email)

fun InviteGuest.text(): String =
  nameAndAddress(name, email) + (if (self) " (you)" else "") + ": " + (INVITE_ANSWERS.firstOrNull { it.first == status }?.second ?: "no answer yet")

/** Shows [response] at once, then what the server made of it; when that fails, [invite] again (and the error is the caller's). */
suspend fun answerInvite(invite: Invite, response: String, show: suspend (Invite) -> Unit, send: suspend () -> Invite) {
  show(invite.answered(response))
  val now = try {
    send()
  } catch (e: Exception) {
    show(invite)
    throw e
  }
  show(now)
}
