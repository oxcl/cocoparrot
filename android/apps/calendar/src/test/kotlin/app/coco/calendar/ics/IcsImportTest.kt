package app.coco.calendar.ics

import app.coco.calendar.at
import app.coco.calendar.core.Attendee
import app.coco.calendar.core.EventKind
import app.coco.calendar.core.Response
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Remote
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.rows
import app.coco.core.store.JdbcSqlDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** .ics files in and out of the phone's calendars, as the server does it (workers/calendar events.spec.ts, ".ics files"). */
class IcsImportTest {
  private val now = at("2026-12-01")
  private var ids = 0
  private val repo = CalendarRepository(JdbcSqlDb(LocalDb.SCHEMA), { now }) { "id${++ids}" }
  private val work = own.copy(id = "work", name = "Work", isDefault = false, position = 3)

  init {
    runBlocking { repo.applySync(repo.dirty(0), Remote(rows(listOf(own, work, google.copy(accountEmail = "Me@example.com"))), null, 1)) }
  }

  private fun ics(method: String, vararg events: String) =
    (listOf("BEGIN:VCALENDAR", "METHOD:$method") + events.flatMap { listOf("BEGIN:VEVENT", it, "END:VEVENT") } + "END:VCALENDAR").joinToString("\n")
  private fun weekly(extra: String = "", sequence: Int = 0) = "UID:team\nSEQUENCE:$sequence\nSUMMARY:Team\nDTSTART:20261224T090000Z\nDTEND:20261224T100000Z\nRRULE:FREQ=WEEKLY;COUNT=3$extra"
  private val moved = "UID:team\nSUMMARY:Team (late)\nRECURRENCE-ID:20261231T090000Z\nDTSTART:20261231T120000Z\nDTEND:20261231T130000Z"
  private fun load(text: String, calendar: String? = null) = runBlocking { repo.importIcs(IcsParse.parse(text), calendar)!! }
  private fun numbers(p: IcsPlan) = listOf(p.created, p.updated, p.remove.size)
  private val events get() = repo.state.value.events
  private val series get() = events.values.single { it.uid == "team" && it.originalStart == null }
  private fun starts() = runBlocking { repo.agenda() }.between(at("2026-12-01"), at("2027-01-31")).map { it.start to it.event.start }

  @Test fun addsUpdatesAndCancelsByUid() {
    assertEquals(listOf(2, 0, 0), numbers(load(ics("REQUEST", weekly(), moved))))
    assertEquals(3, starts().size)
    assertEquals("2026-12-31T12:00", starts()[1].second)
    assertEquals(series.id, events.values.single { it.originalStart != null }.seriesId)

    runBlocking { repo.updateEvent(series.id, series.copy(color = "#112233")) }
    assertEquals(listOf(0, 1, 0), numbers(load(ics("REQUEST", weekly("\nLOCATION:Room 2", 3)))))
    // What the file says is new, what was chosen here stays.
    assertEquals(listOf("Room 2", 3, "#112233"), listOf(series.location, series.sequence, series.color))
    val old = load(ics("REQUEST", weekly("\nLOCATION:Room 1", 2)))
    assertEquals(listOf(0, 0, 0), numbers(old))
    assertTrue("newer version" in old.notes.single())
    assertTrue("it waits to be synced", !runBlocking { repo.dirty(1) }.isEmpty)

    val file = repo.icsOf(events.values.single { it.originalStart != null }.id)!!
    assertTrue(file, "RRULE:FREQ=WEEKLY;COUNT=3" in file && "RECURRENCE-ID" in file)
    // The file brings the same back.
    val again = IcsParse.parse(file).events
    assertEquals(listOf("2026-12-24T09:00", "2026-12-31T12:00"), again.map { it.start })

    load(ics("CANCEL", "UID:team\nSEQUENCE:4\nRECURRENCE-ID:20270107T090000Z\nDTSTART:20270107T090000Z\nSTATUS:CANCELLED"))
    assertEquals(2, starts().size)
    assertEquals(listOf(0, 0, 2), numbers(load(ics("CANCEL", weekly("", 5)))))
    assertTrue(events.isEmpty())
  }

  @Test fun goesIntoTheChosenCalendarAndNeverIntoAnotherKind() {
    load(ics("PUBLISH", weekly()), "work")
    assertEquals("work", series.calendarId)
    load(ics("PUBLISH", "UID:b\nDTSTART:20261224"), "google")
    assertEquals("own", events.values.single { it.uid == "b" }.calendarId)
  }

  @Test fun whatWasDeletedHereStaysDeletedUntilAFileIsAboutIt() {
    load(ics("PUBLISH", weekly()))
    runBlocking { repo.deleteEvent(series.id, app.coco.calendar.core.Scope.THIS, "2026-12-31T09:00") }
    load(ics("PUBLISH", weekly("", 1)))
    assertEquals(listOf("2026-12-31T09:00"), series.exdates)
    load(ics("REQUEST", moved.replace("SUMMARY", "SEQUENCE:2\nSUMMARY")))
    assertEquals(emptyList<String>(), series.exdates)
    assertEquals(3, starts().size)
  }

  @Test fun anOccurrenceThatCameFirstJoinsItsSeries() {
    load(ics("REQUEST", moved))
    assertNull(events.values.single().seriesId)
    load(ics("REQUEST", weekly()), "work")
    val one = events.values.single { it.originalStart != null }
    assertEquals(series.id to "work", one.seriesId to one.calendarId)
  }

  @Test fun findsThePersonAmongTheGuestsAndKeepsReminders() {
    load(ics("REQUEST", "UID:a\nDTSTART:20261224T090000Z\nATTENDEE;PARTSTAT=TENTATIVE:mailto:me@example.com\nATTENDEE:mailto:bo@example.com"))
    val e = events.values.single()
    assertEquals(listOf(true, false), e.attendees.map(Attendee::self))
    assertEquals(Response.TENTATIVE, e.response)

    runBlocking { repo.createEvent(app.coco.calendar.reminder("r", "2026-12-24T09:00")) }
    load(repo.icsOf("r")!!.replace("SUMMARY:r", "SUMMARY:Stove"))
    val r = repo.state.value.event("r")!!
    assertEquals(listOf("Stove", EventKind.REMINDER, 0), listOf(r.title, r.kind, r.alerts!!.single().before))
  }

}
