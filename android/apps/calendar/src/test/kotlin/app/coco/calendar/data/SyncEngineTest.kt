package app.coco.calendar.data

import app.coco.calendar.at
import app.coco.calendar.core.Response
import app.coco.calendar.event
import app.coco.core.network.ApiException
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoJson
import app.coco.core.store.JdbcSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private object Token : BearerTokenProvider {
  override suspend fun accessToken() = "tok"
  override suspend fun refreshAfterRejected(rejected: String): String? = null
}

/** The sync loop and the client against a scripted server. */
class SyncEngineTest {
  private class Call(val method: HttpMethod, val url: String, val body: String) {
    val json: JsonObject get() = CocoJson.parseToJsonElement(body).jsonObject
  }

  private val calls = ArrayList<Call>()
  private val now = at("2026-12-01")
  private val db = JdbcSqlDb(LocalDb.SCHEMA)
  private val repo = CalendarRepository(db, { now })
  private val calendar = """{"id":"own","name":"Calendar","color":"#d93025","kind":"own","visible":true,"isDefault":true,"alerts":[{"before":10,"style":"notification","snoozeMin":10,"nagEveryMin":10,"nagMax":6}],"allDayAlerts":[],"position":0,"updatedAt":1}"""

  private fun api(vararg answers: String, status: HttpStatusCode = HttpStatusCode.OK) = MockEngine { req ->
    assertEquals("Bearer tok", req.headers[HttpHeaders.Authorization])
    calls += Call(req.method, req.url.toString(), String(req.body.toByteArray()))
    respond(answers[minOf(calls.size, answers.size) - 1], status, headersOf(HttpHeaders.ContentType, "application/json"))
  }.let { CalendarApi({ "https://c.test/" }, Token, it) }

  private fun answer(cursor: Int, calendars: String = "", events: String = "", more: Boolean = false, rejected: String = "") =
    """{"cursor":$cursor,"more":$more,"settings":{"timeZone":"Europe/Berlin","weekStart":"saturday"},"calendars":[$calendars],"events":[$events],"alerts":[],"rejected":[$rejected]}"""

  @Test fun readsEveryPageAndSkipsWhatItCantRead() = runTest {
    val bad = ArrayList<Exception>()
    val api = api(
      answer(5, calendar, more = true),
      answer(9, events = """{"id":"e","calendarId":"own","uid":"u","title":"Dentist","allDay":false,"start":"2026-12-24T10:00","end":"2026-12-24T11:00","timeZone":"Europe/Berlin","response":"new-answer","somethingNew":1,"createdAt":1,"updatedAt":1},{"id":"broken","exdates":7},{"deleted":true}"""),
    )
    SyncEngine(repo, { bad += it }) { api }.sync()
    assertEquals(listOf("https://c.test/api/v1/sync"), calls.map { it.url }.distinct())
    assertEquals(listOf(0L, 5L), calls.map { it.json["cursor"]!!.jsonPrimitive.long })
    assertEquals(9L, repo.cursor())
    val snap = repo.state.value
    assertEquals(5, snap.settings.weekStart.day)
    assertEquals(setOf("e"), snap.events.keys)
    assertNull(snap.event("e")!!.response)
    assertEquals(10, snap.alertsOf(snap.event("e")!!).single().before)
    assertEquals(2, bad.size)
  }

  @Test fun sendsChangesWithTheirNullsAndTakesBackWhatWasRefused() = runTest {
    SyncEngine(repo) { api(answer(1, calendar)) }.sync()
    calls.clear()
    repo.createEvent(event("e", "2026-12-24T10:00"))
    val engine = SyncEngine(repo) { api(answer(2, events = """{"id":"e","deleted":true,"updatedAt":1}""", rejected = """{"kind":"event","id":"e","error":"No room"}""")) }
    engine.sync()
    assertEquals(1, calls.size)
    val sent = calls[0].json["events"]!!.jsonArray.single().jsonObject
    assertEquals(setOf("null"), listOf("alerts", "rrule", "seriesId", "color", "response").map { sent[it].toString() }.toSet())
    assertTrue(repo.state.value.events.isEmpty())
    assertTrue(repo.dirty(10).isEmpty)
    assertEquals("No room", repo.rejected.value.single().error)
    // Heard of by a sync in the background: the next start of the app still says it.
    val again = CalendarRepository(db, { now })
    again.load()
    assertEquals("No room", again.rejected.value.single().error)
    again.clearRejected()
    assertTrue(again.rejected.value.isEmpty())
    val third = CalendarRepository(db, { now })
    third.load()
    assertTrue(third.rejected.value.isEmpty())
  }

  @Test fun aCalendarThatCouldNotBeDeletedComesBackWithItsEvents() = runTest {
    val other = """{"id":"b","name":"B","kind":"own","isDefault":false,"updatedAt":1}"""
    val inB = """{"id":"e","calendarId":"b","uid":"e","title":"e","start":"2026-12-24","end":"2026-12-25","allDay":true,"updatedAt":1}"""
    SyncEngine(repo) { api(answer(3, "$calendar,$other", inB)) }.sync()
    calls.clear()
    repo.deleteCalendar("b")
    val api = api(
      answer(3, other.replace("\"isDefault\":false", "\"isDefault\":true"), rejected = """{"kind":"calendar","id":"b","error":"It is the default"}"""),
      answer(3, "$calendar,$other", inB),
    )
    SyncEngine(repo) { api }.sync()
    assertEquals(listOf(3L, 0L), calls.map { it.json["cursor"]!!.jsonPrimitive.long })
    assertEquals(setOf("e"), repo.state.value.events.keys)
  }

  @Test fun aFailureKeepsTheChanges() = runTest {
    SyncEngine(repo) { api(answer(1, calendar)) }.sync()
    repo.createEvent(event("e", "2026-12-24T10:00"))
    try {
      SyncEngine(repo) { api("""{"error":"Down"}""", status = HttpStatusCode.ServiceUnavailable) }.sync()
      fail()
    } catch (e: ApiException) {
      assertEquals("Down", e.message)
    }
    assertEquals(1, repo.dirty(10).size)
  }

  @Test fun theCallsThatNeedTheServer() = runTest {
    val api = api(
      "{}",
      """{"method":"PUBLISH","events":[{"uid":"u","title":"T","allDay":true,"start":"2026-12-24","end":"2026-12-25","alerts":null}],"notes":["n"]}""",
      """{"created":1,"updated":0,"removed":0,"eventIds":["a"],"notes":[]}""",
      """{"calendars":[{"id":"g","kind":"external","error":"Connect the account again in Coco Mail","updatedAt":1}]}""",
    )
    api.respond("a/b", Response.TENTATIVE)
    assertEquals("T", api.parseIcs("BEGIN").events.single().title)
    assertEquals(listOf("a"), api.importIcs("BEGIN", "own").eventIds)
    assertEquals("Connect the account again in Coco Mail", api.refresh().single().error)
    assertEquals(
      listOf(
        "https://c.test/api/v1/events/a%2Fb/respond" to """{"response":"tentative"}""",
        "https://c.test/api/v1/ics/parse" to """{"ics":"BEGIN"}""",
        "https://c.test/api/v1/ics/import" to """{"ics":"BEGIN","calendarId":"own"}""",
        "https://c.test/api/v1/refresh" to "{}",
      ),
      calls.map { it.url to it.body },
    )
  }
}
