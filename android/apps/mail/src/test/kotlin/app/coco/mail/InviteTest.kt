package app.coco.mail

import app.coco.core.calendar.Calendar
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A message as the server sends it with an invitation (docs/mail/API.md "Calendar invitations"). */
const val INVITE_MESSAGE = """{"id":"m1","subject":"Invitation","text":"You are invited","labels":["INBOX"],"attachments":[],"invite":{
  "method":"REQUEST","attachmentId":null,"events":[{"uid":"u1","sequence":1,"title":"Team dinner","location":"Café Zeit, Berlin","notes":"Bring cake","url":"","allDay":false,
  "start":"2026-12-24T18:30","end":"2026-12-24T20:30","timeZone":"Europe/Berlin","rrule":"FREQ=WEEKLY","repeats":true,"repeatText":"Every week on Thu",
  "organizer":{"name":"The Boss","email":"boss@corp.test"},"attendees":[{"name":"Me","email":"me@gmail.com","status":"needs-action","self":true},{"name":"","email":"ann@corp.test","status":"accepted","self":false}],
  "startAt":1798133400000,"endAt":1798140600000,"me":{"email":"me@gmail.com"},"calendar":null,"eventId":null,"response":null,"outdated":false}],
  "notes":["One date was unreadable"],"canRespond":true,"more":0}}"""

class InviteTest {
  private val berlin = ZoneId.of("Europe/Berlin")
  private val message = CocoJson.decodeFromString(FullMessage.serializer(), INVITE_MESSAGE)
  private val invite = message.invite!!
  private val event = invite.events.single()
  private val all = listOf("read", "send", "organize")
  private fun Invite.with(change: (InviteEvent) -> InviteEvent) = copy(events = events.map(change))
  private fun Invite.label(scopes: List<String> = all) = (action(scopes) as? InviteAction.Import)?.label

  @Test fun theServersInviteIsRead_andOthersHaveNone() {
    assertTrue(invite.canRespond)
    assertEquals("boss@corp.test", event.organizer?.email)
    assertTrue(event.attendees[0].self)
    assertNull(event.calendar)
    assertNull(CocoJson.decodeFromString(FullMessage.serializer(), """{"id":"x","invite":null}""").invite)
    assertNull(CocoJson.decodeFromString(FullMessage.serializer(), """{"id":"x"}""").invite)
  }

  @Test fun whenItIs_inBothCalendarsAndThisPhonesZone() {
    fun InviteEvent.lines(calendar: Calendar = Calendar.Gregorian, zone: ZoneId = berlin, h24: Boolean = true) = whenLines(calendar, zone, h24, Locale.US)
    assertEquals(listOf("Thu, Dec 24, 2026 · 3 Dey 1405", "18:30 – 20:30"), event.lines())
    assertEquals(listOf("Thu, 3 Dey 1405 · Dec 24, 2026", "6:30 PM – 8:30 PM"), event.lines(Calendar.Jalali, h24 = false))
    assertEquals(listOf("Fri, Dec 25, 2026 · 4 Dey 1405", "02:30 – 04:30"), event.lines(zone = ZoneId.of("Asia/Tokyo")))
    assertEquals(listOf("Thu, Dec 24, 2026 · 3 Dey 1405", "18:30 –", "Fri, Dec 25, 2026 · 4 Dey 1405", "02:30"), event.copy(endAt = event.startAt + 8 * 3_600_000).lines())
    assertEquals("18:30", event.copy(endAt = event.startAt).lines().last())
    val day = 1768003200000 // 10 January 2026, midnight UTC
    val allDay = event.copy(allDay = true, startAt = day, endAt = day + 86_400_000)
    assertEquals(listOf("Sat, Jan 10, 2026 · 20 Dey 1404", "All day"), allDay.lines(zone = ZoneId.of("America/New_York")))
    assertEquals(listOf("Sat, Jan 10, 2026 · 20 Dey 1404 –", "Sun, Jan 11, 2026 · 21 Dey 1404", "All day"), allDay.copy(endAt = day + 2 * 86_400_000).lines())
  }

  @Test fun whatCanBeDone_followsTheInvitationTheCalendarAndThePermissions() {
    assertEquals(InviteAction.Respond, invite.action(all))
    assertEquals("Add to calendar", invite.label(listOf("read", "organize")))
    assertNull(invite.action(listOf("read")))
    val file = invite.copy(canRespond = false)
    assertEquals("Add to calendar", file.label())
    assertEquals("Add all 5 events to calendar", file.copy(more = 4).label())
    val mine: (InviteEvent) -> InviteEvent = { it.copy(eventId = "e1", calendar = InviteCalendar("Private")) }
    val external: (InviteEvent) -> InviteEvent = { it.copy(eventId = "x1", calendar = InviteCalendar("Work", external = true), outdated = true) }
    assertNull(file.with(mine).action(all))
    assertEquals("Update", file.with { mine(it).copy(outdated = true) }.label())
    assertNull(file.with(external).action(all))
    val cancelled = file.copy(method = "CANCEL")
    assertEquals("Remove from calendar", cancelled.with(mine).label())
    assertNull(cancelled.action(all))
    assertNull(cancelled.with(external).action(all))
    assertNull(file.copy(method = "REPLY").action(all))
  }

  @Test fun people() {
    assertEquals("The Boss <boss@corp.test>", event.organizer!!.text())
    assertEquals(listOf("Me <me@gmail.com> (you): no answer yet", "ann@corp.test: Yes"), event.attendees.map { it.text() })
  }

  @Test fun anAnswerShowsAtOnce_andIsPutBackWhenItFails() = runTest {
    val shown = mutableListOf<String?>()
    answerInvite(invite, "accepted", { shown += it.response }) { invite.answered("accepted").copy(notes = emptyList()) }
    assertEquals(listOf("accepted", "accepted"), shown)
    shown.clear()
    val error = runCatching { answerInvite(invite.answered("tentative"), "declined", { shown += it.response }) { throw ApiException(502, "bad_gateway", "no") } }.exceptionOrNull()
    assertTrue(error is ApiException)
    assertEquals(listOf("declined", "tentative"), shown)
  }

  @Test fun api_answersAndImports() = runTest {
    val seen = mutableListOf<String>()
    val engine = MockEngine { req ->
      seen += "${req.method.value} ${req.url.encodedPath} ${String(req.body.toByteArray())}"
      respond("""{"method":"REQUEST","events":[{"uid":"u1","response":"accepted"}],"canRespond":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    val api = MailApi("https://mail.test", null, engine)
    assertEquals("accepted", api.respondInvite(1, "AA/B=", "accepted").response)
    api.importInvite(1, "m1")
    assertEquals(listOf("""POST /api/messages/1/AA%2FB%3D/invite/respond {"response":"accepted"}""", "POST /api/messages/1/m1/invite/import {}"), seen)
  }

  @Test fun offlineCopiesKeepTheirCard() = runTest {
    val db = JdbcSqlDb()
    try {
      val engine = MockEngine { respond(INVITE_MESSAGE, headers = headersOf(HttpHeaders.ContentType, "application/json")) }
      val cache = MailCache(CocoStore(db), MailApi("https://mail.test", null, engine))
      val item = MailItem(account_id = 1, id = "m1", internal_date = 1)
      cache.message(item)
      assertEquals(invite, cache.cachedMessage(1, "m1")?.invite)
      cache.updateMessage(item) { it.copy(invite = invite.answered("declined")) }
      assertEquals("declined", cache.cachedMessage(1, "m1")?.invite?.response)
    } finally { db.close() }
  }
}
