package app.coco.calendar.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.coco.calendar.at
import app.coco.calendar.core.Alert
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.MarkIcon
import app.coco.calendar.core.WeekStart
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.rows
import app.coco.core.network.CocoJson
import app.coco.core.store.AndroidSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The calendar as the only copy: without an account, at the first sign-in, after signing out, and with an older version's data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WithoutAccountTest {
  private var now = at("2026-12-01T12:00")
  private var ids = 0
  private fun open(name: String = "calendar.db") = AndroidSqlDb(ApplicationProvider.getApplicationContext(), name, LocalDb.VERSION, LocalDb.SCHEMA, LocalDb.UPGRADES)
  private val db = open()
  private val repo = CalendarRepository(db, { now }) { "id${++ids}" }
  private var account: String? = null

  /** A server that keeps rows by id, the newest of each, and answers with all of them from cursor 0. */
  private inner class Server(vararg calendars: EventCalendar) {
    val tables = listOf("calendars", "events", "alerts", "marks").associateWith { LinkedHashMap<String, JsonElement>() }
    var weekStart = "monday"
    val sent = ArrayList<Int>()
    init { calendars.forEach { tables["calendars"]!![it.id] = Rows.Calendars.toJson(Rows.Calendars.put(it)) } }
    fun titles(calendar: String) = tables["events"]!!.values.filter { it.jsonObject["calendarId"]?.jsonPrimitive?.content == calendar }.map { it.jsonObject["title"]!!.jsonPrimitive.content }
    fun add(calendar: String, title: String) { tables["events"]!![title] = Rows.Events.toJson(Rows.Events.put(event(title, "2026-12-20", "2026-12-21", calendarId = calendar))) }
    val calendars get() = tables["calendars"]!!.values.filter { "deleted" !in it.jsonObject }.map { it.jsonObject["name"]!!.jsonPrimitive.content to it.jsonObject["isDefault"]!!.jsonPrimitive.content.toBoolean() }

    val api = CalendarApi({ "https://c.test/" }, null, MockEngine { req ->
      val body = CocoJson.parseToJsonElement(String(req.body.toByteArray())).jsonObject
      val answer = if (req.url.encodedPath.endsWith("settings")) {
        weekStart = body["weekStart"]!!.jsonPrimitive.content
        "{}"
      } else {
        sent += tables.keys.sumOf { body[it]!!.jsonArray.size }
        for ((name, table) in tables) for (row in body[name]!!.jsonArray) table[(row.jsonObject["id"] ?: row.jsonObject["key"])!!.jsonPrimitive.content] = row
        val all = body["cursor"]!!.jsonPrimitive.long == 0L
        buildJsonObject {
          put("cursor", 7)
          put("settings", buildJsonObject { put("timeZone", "Europe/Berlin"); put("weekStart", weekStart) })
          for ((name, table) in tables) put(name, kotlinx.serialization.json.JsonArray(if (all) table.values.toList() else emptyList()))
        }.toString()
      }
      respond(answer, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    })
  }

  private fun sync(server: Server, who: String? = account) = runBlocking { SyncEngine(repo, { who?.let { Owner(it, it) } }) { server.api }.sync() }
  private fun <T> run(block: suspend CalendarRepository.() -> T): T = runBlocking { repo.block() }
  private val here get() = repo.state.value
  private fun titles() = here.events.values.map { it.title }.toSet()
  private fun mine(title: String) = run { createEvent(event("", "2026-12-24", "2026-12-25", calendarId = here.defaultCalendar!!.id).copy(title = title)) }
  private fun start() = run { begin() }

  @Test fun aPhoneWithoutAccountHasACalendarAndKeepsIt() {
    start()
    mine("Trip")
    sync(Server(own), who = null)
    val again = CalendarRepository(open()).also { runBlocking { it.begin() } }.state.value
    assertEquals(listOf("Calendar"), again.calendars.map { it.name })
    assertTrue(again.defaultCalendar!!.isDefault)
    assertEquals(listOf("Trip"), again.events.values.map { it.title })
  }

  @Test fun theFirstSignInMakesOneCalendarOfTheTwo() {
    start()
    val trip = mine("Trip")
    run { setMark((trip as Saved.Done).event!!, MarkIcon.TRAVEL, "") }
    run { setWeekStart(WeekStart.SATURDAY) }
    val server = Server(own.copy(id = "s", alerts = listOf(Alert(30)))).apply { add("s", "Old"); weekStart = "sunday" }
    sync(server, "me")
    assertEquals(listOf("s"), here.calendars.map { it.id })
    assertEquals(setOf("Trip", "Old"), titles())
    assertEquals(listOf("Calendar" to true), server.calendars)
    assertEquals(setOf("Trip", "Old"), server.titles("s").toSet())
    // The calendar in use stays as it is, and what was made here rings as it did.
    assertEquals(listOf(Alert(30)), here.defaultCalendar!!.alerts)
    assertEquals(listOf(-540), here.alertsOf(here.events.values.single { it.title == "Trip" }).map { it.before })
    assertEquals(1, server.tables["marks"]!!.size)
    assertEquals("the account's setting counts", WeekStart.SUNDAY, here.settings.weekStart)
    assertFalse(run { hasUnsent() })
    server.sent.clear()
    sync(server, "me")
    assertEquals("only once", listOf(0), server.sent)
  }

  @Test fun anEmptyServerTakesTheCalendarAsItIsHere() {
    start()
    run { changeCalendar(here.defaultCalendar!!.id) { it.copy(name = "Private", color = "#1f4a93") } }
    mine("Trip")
    run { setWeekStart(WeekStart.SATURDAY) }
    val server = Server(own.copy(id = "s"))
    sync(server, "me")
    assertEquals(listOf("Private" to true), server.calendars)
    assertEquals(listOf("Trip"), server.titles("s"))
    assertEquals("saturday", server.weekStart)
    assertEquals("#1f4a93", here.defaultCalendar!!.color)
  }

  @Test fun anotherCalendarStaysOneOfItsOwn() {
    start()
    run { changeCalendar(here.defaultCalendar!!.id) { it.copy(name = "Private") } }
    mine("Trip")
    val server = Server(own.copy(id = "s")).apply { add("s", "Old") }
    sync(server, "me")
    assertEquals(setOf("Calendar" to true, "Private" to false), server.calendars.toSet())
    assertEquals("s", here.defaultCalendar!!.id)
    assertEquals(1, here.calendars.count { it.isDefault })
    assertEquals(setOf("Trip", "Old"), titles())
  }

  @Test fun anUntouchedPhoneChangesNothingOnTheServer() {
    start()
    val server = Server(own.copy(id = "s", name = "Home")).apply { add("s", "Old") }
    sync(server, "me")
    assertEquals(listOf("Home" to true), server.calendars)
    assertEquals(listOf("s"), here.calendars.map { it.id })
    assertEquals(0, server.sent.sum())
  }

  @Test fun dataThatWasSyncedBeforeIsTheAccountsAndNothingIsJoined() {
    // As the version before left it: calendars and a cursor, and no word of whose they are.
    run { applySync(dirty(0), Remote(rows(listOf(own, google), listOf(event("a", "2026-12-24"))), null, 7)) }
    start()
    val server = Server()
    sync(server, "me")
    assertEquals("me", repo.owner.value?.key)
    assertEquals(listOf(own, google), here.calendars)
    assertEquals(listOf(0), server.sent)
  }

  @Test fun anotherAccountsDataIsNotSentBeforeThePersonSaysSo() {
    start()
    mine("Trip")
    sync(Server(own.copy(id = "s")), "me")
    val other = Server(own.copy(id = "o")).apply { add("o", "Theirs") }
    sync(other, "you")
    assertEquals(emptyList<Int>(), other.sent)
    assertEquals(setOf("Trip"), titles())
    runBlocking { SyncEngine(repo, { Owner("you", "you") }) { other.api }.apply { leave(keep = true); sync() } }
    assertEquals(setOf("Trip", "Theirs"), titles())
    assertEquals(setOf("Trip", "Theirs"), other.titles("o").toSet())
    assertEquals("you", repo.owner.value?.key)
  }

  @Test fun signingOutKeepsOrRemoves() {
    run { applySync(dirty(0), Remote(rows(listOf(own, google), listOf(event("a", "2026-12-24"), event("g", "2026-12-24", calendarId = "google"))), null, 7)) }
    run { claim(Owner("me", "me")) }
    run { release() }
    assertEquals(setOf("a"), titles())
    assertEquals(listOf("own"), here.calendars.map { it.id })
    assertNull(repo.owner.value?.key)
    assertEquals(0L, run { cursor() })
    // Back to the same account: the same rows, once.
    val server = Server(own, google).apply { tables["events"]!!["a"] = Rows.Events.toJson(Rows.Events.put(event("a", "2026-12-24"))) }
    sync(server, "me")
    assertEquals(setOf("a"), titles())
    assertEquals(listOf("own", "google"), here.calendars.map { it.id })
    assertEquals(1, server.calendars.count { it.second })

    run { clear() }
    assertTrue(titles().isEmpty())
    assertEquals(listOf("Calendar"), here.calendars.map { it.name })
    assertNull(repo.owner.value?.key)
  }

  @Test fun anInterruptedFirstSyncGoesOnWhereItWas() {
    start()
    mine("Trip")
    val server = Server(own.copy(id = "s")).apply { add("s", "Old") }
    // Everything has been read, and the app was closed before the calendars became one.
    run { claim(Owner("me", "me")) }
    runBlocking { repo.applySync(repo.dirty(0), Remote(rows(listOf(own.copy(id = "s")), listOf(event("Old", "2026-12-20", calendarId = "s"))), null, 7)) }
    sync(server, "me")
    assertEquals(listOf("s"), here.calendars.map { it.id })
    assertEquals(setOf("Trip", "Old"), server.titles("s").toSet())
  }

  @Test fun anOlderVersionsDataComesAlong() {
    val v1 = LocalDb.SCHEMA.filter { "event_marks" !in it } + "CREATE TABLE alarm_states (key TEXT PRIMARY KEY)"
    AndroidSqlDb(ApplicationProvider.getApplicationContext(), "old.db", 1, v1).apply {
      exec("INSERT INTO calendars (id, json, updated_at) VALUES (?, ?, 1)", "own", Rows.Calendars.encode(own))
      exec("INSERT INTO events (id, calendar_id, json, updated_at) VALUES (?, ?, ?, 1)", "a", "own", Rows.Events.encode(event("a", "2026-12-24")))
    }
    val old = CalendarRepository(open("old.db"))
    runBlocking { old.setMark(event("a", "2026-12-24"), MarkIcon.STAR, "") }
    assertEquals(setOf("a"), old.state.value.events.keys)
    assertEquals(MarkIcon.STAR, old.state.value.marks["a"]?.icon)
    assertEquals("every version has its upgrade", (2..LocalDb.VERSION).toSet(), LocalDb.UPGRADES.keys)
  }
}
