package app.coco.calendar.data

import app.coco.calendar.at
import app.coco.calendar.core.Alert
import app.coco.calendar.core.CalendarSettings
import app.coco.calendar.core.Draft
import app.coco.calendar.core.Event
import app.coco.calendar.core.Scope
import app.coco.calendar.core.SeriesEdit
import app.coco.calendar.core.WeekStart
import app.coco.calendar.core.EventMark
import app.coco.calendar.core.MarkIcon
import app.coco.calendar.core.alertsKey
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.reminder
import app.coco.calendar.rows
import app.coco.core.store.JdbcSqlDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CalendarRepositoryTest {
  private var now = at("2026-12-01T12:00")
  private var ids = 0
  private val db = JdbcSqlDb(LocalDb.SCHEMA)
  private val repo = CalendarRepository(db, { now }) { "new${++ids}" }

  private val weekly = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;BYDAY=MO")

  @Before fun calendars() = receive(rows(listOf(own, google)))

  private fun receive(rows: RowSet, sent: Dirty? = null, cursor: Long = 1) = runBlocking { repo.applySync(sent ?: repo.dirty(0), Remote(rows, null, cursor)) }
  private fun <T> run(block: suspend CalendarRepository.() -> T): T = runBlocking { repo.block() }
  private fun Saved.event(): Event = (this as Saved.Done).event!!
  private val events get() = repo.state.value.events
  private fun starts(from: String = "2026-12-01", to: String = "2027-01-12") = run { agenda() }.between(at(from), at(to)).map { "${it.event.title} ${app.coco.core.calendar.Zones.toLocal(it.startAt, "Europe/Berlin")}" }

  @Test fun createsAndSurvivesARestart() {
    val saved = run { createEvent(Event(calendarId = "own", title = "Dentist", start = "2026-12-24T10:00", end = "2026-12-24T11:00", timeZone = "Europe/Berlin")) }.event()
    assertEquals("new1", saved.id)
    assertEquals("new1", saved.uid)
    assertEquals(now, saved.createdAt)
    val again = CalendarRepository(db, { now })
    assertTrue(!again.state.value.loaded)
    runBlocking { again.load() }
    assertEquals(saved, again.state.value.event("new1"))
    assertEquals(2, again.state.value.calendars.size)
  }

  @Test fun refusesWhatTheServerWould() {
    fun refused(s: Saved) = assertTrue("$s", s is Saved.Refused)
    refused(run { createEvent(event("", "2026-12-24T10:00", calendarId = "google")) })
    refused(run { createEvent(event("", "2026-12-24T10:00", "2026-12-24T09:00")) })
    refused(run { updateEvent("nope", event("", "2026-12-24T10:00")) })
    receive(rows(events = listOf(event("x", "2026-12-24T10:00", calendarId = "google"), event("e", "2026-12-24T10:00"))))
    refused(run { updateEvent("x", event("x", "2026-12-24T12:00")) })
    refused(run { deleteEvent("x") })
    refused(run { updateEvent("e", event("e", "2026-12-24T12:00", calendarId = "google")) })
    refused(run { deleteCalendar("own") })
    refused(run { deleteCalendar("google") })
    assertTrue(run { dirty(10) }.isEmpty)
  }

  @Test fun changesOneOccurrence() {
    receive(rows(events = listOf(weekly)))
    val row = run { updateEvent("s", weekly.copy(title = "x", start = "2026-12-15T12:00", end = "2026-12-15T13:00"), Scope.THIS, "2026-12-14T10:00") }.event()
    assertEquals("s" to "2026-12-14T10:00", row.seriesId to row.originalStart)
    assertEquals("s", row.uid)
    assertNull(row.rrule)
    assertEquals(listOf("s 2026-12-07T10:00", "x 2026-12-15T12:00", "s 2026-12-21T10:00"), starts(to = "2026-12-28"))
    // Again: the same row. By its own id too.
    assertEquals(row.id, run { updateEvent(row.id, row.copy(title = "y"), Scope.THIS) }.event().id)
    assertEquals(2, events.size)
    // Deleting it takes the row away and leaves a hole.
    run { deleteEvent("s", Scope.THIS, "2026-12-14T10:00") }
    assertEquals(setOf("s"), events.keys)
    assertEquals(listOf("2026-12-14T10:00"), events["s"]!!.exdates)
    assertTrue("there is no such occurrence any more", run { updateEvent("s", weekly, Scope.THIS, "2026-12-14T10:00") } is Saved.Refused)
    assertEquals(setOf("s", row.id), run { dirty(10) }.rows.events.map { it.id }.toSet())
  }

  private fun withChanges() = receive(rows(events = listOf(
    weekly.copy(rrule = "FREQ=WEEKLY;COUNT=6;BYDAY=MO", exdates = listOf("2026-12-14T10:00", "2027-01-04T10:00")),
    event("early", "2026-12-08T10:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-07T10:00"),
    event("late", "2026-12-29T10:00", uid = "s").copy(seriesId = "s", originalStart = "2026-12-28T10:00"),
  )))

  @Test fun changesThisAndTheFollowing() {
    withChanges()
    val new = run { updateEvent("s", events["s"]!!.copy(title = "new", start = "2026-12-21T10:00", end = "2026-12-21T12:00"), Scope.FOLLOWING, "2026-12-21T10:00") }.event()
    assertNotEquals("s", new.uid)
    assertEquals("FREQ=WEEKLY;COUNT=4;BYDAY=MO", new.rrule)
    assertEquals(listOf("2027-01-04T10:00"), new.exdates)
    assertEquals("FREQ=WEEKLY;UNTIL=20261214T100000;BYDAY=MO", events["s"]!!.rrule)
    assertEquals(listOf("2026-12-14T10:00"), events["s"]!!.exdates)
    assertEquals("s" to "s", events["early"]!!.let { it.seriesId to it.uid })
    assertEquals(new.id to new.uid, events["late"]!!.let { it.seriesId to it.uid })
    assertEquals(listOf("early 2026-12-08T10:00", "new 2026-12-21T10:00", "late 2026-12-29T10:00", "new 2027-01-11T10:00"), starts())
  }

  @Test fun followingAtAnotherTimeLeavesNothingOfTheOldTimes() {
    withChanges()
    val new = run { updateEvent("s", events["s"]!!.copy(title = "new", start = "2026-12-22T09:00", end = "2026-12-22T10:00"), Scope.FOLLOWING, "2026-12-21T10:00") }.event()
    assertEquals("every Tuesday now", "FREQ=WEEKLY;COUNT=4;BYDAY=TU", new.rrule)
    assertTrue(new.exdates.isEmpty())
    assertEquals(setOf("s", "early", new.id), events.keys)
    assertTrue(run { dirty(10) }.rows.events.any { it is Change.Delete && it.id == "late" })
  }

  @Test fun followingFromTheFirstIsAll() {
    receive(rows(events = listOf(weekly)))
    assertEquals("s", run { updateEvent("s", weekly.copy(title = "all"), Scope.FOLLOWING, "2026-12-07T10:00") }.event().id)
    run { deleteEvent("s", Scope.FOLLOWING, "2026-12-07T10:00") }
    assertTrue(events.isEmpty())
  }

  @Test fun changesAll() {
    withChanges()
    // The third one was open: an hour later there is an hour later everywhere, and the first stays the first.
    val same = run { updateEvent("s", events["s"]!!.copy(title = "new", start = "2026-12-21T10:00", end = "2026-12-21T10:30"), Scope.ALL, "2026-12-21T10:00") }.event()
    assertEquals("2026-12-07T10:00" to "2026-12-07T10:30", same.start to same.end)
    assertEquals(2, same.exdates.size)
    assertEquals(setOf("s", "early", "late"), events.keys)
    val later = run { updateEvent("s", same.copy(start = "2026-12-21T11:00", end = "2026-12-21T11:30"), Scope.ALL, "2026-12-21T10:00") }.event()
    assertEquals("2026-12-07T11:00", later.start)
    assertTrue(later.exdates.isEmpty())
    assertEquals(setOf("s"), events.keys)
    val once = run { updateEvent("s", later.copy(rrule = null, start = "2026-12-21T11:00", end = "2026-12-21T11:30"), Scope.ALL, "2026-12-21T11:00") }.event()
    // Without repeating, what is left of the series is its first one, as on the server.
    assertEquals("2026-12-07T11:00", once.start)
    assertEquals(listOf("new 2026-12-07T11:00"), starts())
  }

  @Test fun theRuleFollowsAMovedDay() {
    fun moved(rule: String, from: String, to: String) = SeriesEdit.movedRule(rule, from, to)
    assertEquals("FREQ=WEEKLY;COUNT=6;BYDAY=TU", moved("FREQ=WEEKLY;COUNT=6;BYDAY=MO", "2026-12-07", "2026-12-08"))
    assertEquals("FREQ=WEEKLY;BYDAY=MO,FR", moved("FREQ=WEEKLY;BYDAY=TH,SU", "2026-12-24", "2026-12-25"))
    assertEquals("FREQ=MONTHLY;BYMONTHDAY=16", moved("FREQ=MONTHLY;BYMONTHDAY=15", "2026-12-15", "2026-12-16"))
    assertEquals("FREQ=MONTHLY;BYMONTHDAY=1,15", moved("FREQ=MONTHLY;BYMONTHDAY=1,15", "2026-12-15", "2026-12-16"))
    assertEquals("FREQ=MONTHLY;BYDAY=3WE", moved("FREQ=MONTHLY;BYDAY=2TU", "2026-12-08", "2026-12-16"))
    assertEquals("FREQ=MONTHLY;BYDAY=-1WE", moved("FREQ=MONTHLY;BYDAY=-1TU", "2026-12-29", "2026-12-30"))
    assertEquals("RSCALE=PERSIAN;FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=2", moved("RSCALE=PERSIAN;FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1", "2026-03-21", "2026-03-22"))
  }

  @Test fun allFromAMovedOccurrenceKeepsItWhereItIs() {
    withChanges()
    run { updateEvent("s", events["late"]!!.copy(title = "new", rrule = events["s"]!!.rrule), Scope.ALL, "2026-12-28T10:00") }
    assertEquals(listOf("early 2026-12-08T10:00", "new 2026-12-21T10:00", "new 2026-12-29T10:00", "new 2027-01-11T10:00"), starts())
  }

  @Test fun aSeriesMovesToAnotherCalendarWithItsRows() {
    withChanges()
    val other = run { createCalendar("Private", "#1f4a93") }
    run { updateEvent("s", events["s"]!!.copy(calendarId = other.id), Scope.ALL) }
    assertEquals(setOf(other.id), events.values.map { it.calendarId }.toSet())
  }

  @Test fun shamsiSeriesSplitInTheirOwnMonths() {
    // 1 Farvardin every year.
    receive(rows(events = listOf(event("n", "2026-03-21", "2026-03-22", "RSCALE=PERSIAN;FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1"))))
    run { deleteEvent("n", Scope.FOLLOWING, "2028-03-20") }
    assertEquals("RSCALE=PERSIAN;FREQ=YEARLY;UNTIL=20270321;BYMONTH=1;BYMONTHDAY=1", events["n"]!!.rrule)
  }

  @Test fun deletesPartsAndAllOfASeries() {
    withChanges()
    run { deleteEvent("s", Scope.FOLLOWING, "2026-12-21T10:00") }
    assertEquals(listOf("early 2026-12-08T10:00"), starts())
    run { deleteEvent("early", Scope.ALL) }
    assertTrue(events.isEmpty())
    val sent = run { dirty(10) }
    assertEquals(setOf("s", "early", "late"), sent.rows.events.filterIsInstance<Change.Delete>().map { it.id }.toSet())
    receive(RowSet(), sent)
    assertTrue(run { dirty(10) }.isEmpty)
    assertEquals(0L, db.query("SELECT COUNT(*) FROM events") { it.long(0) }.single())
  }

  @Test fun ownAlertsOfExternalEvents() {
    val x = event("x", "2026-12-24T10:00", calendarId = "google").copy(seriesId = "gs", alerts = listOf(Alert(30)))
    receive(rows(events = listOf(x)))
    run { setOwnAlerts(x, listOf(Alert(5))) }
    assertEquals("google:gs", x.alertsKey)
    assertEquals(listOf(Alert(5)), repo.state.value.alertsOf(x.copy(id = "another of the series")))
    val json = Rows.Alerts.toJson(run { dirty(10) }.rows.alerts.single()).toString()
    assertTrue(json, """"key":"google:gs"""" in json)
    // The provider's refresh leaves them alone; null takes them back and is sent as null.
    receive(rows(events = listOf(x.copy(alerts = listOf(Alert(60)), updatedAt = 5))))
    assertEquals(listOf(Alert(5)), repo.state.value.alertsOf(x))
    run { setOwnAlerts(x, null) }
    assertEquals(listOf(Alert(60)), repo.state.value.alertsOf(events["x"]!!))
    assertTrue(""""alerts":null""" in Rows.Alerts.toJson(run { dirty(10) }.rows.alerts.single()).toString())
  }

  @Test fun whatTheMonthShowsIsKeptForTheSeriesAndGoesWithItsRest() {
    withChanges()
    run { setMark(events["s"]!!, MarkIcon.NIGHT, "") }
    run { updateEvent("s", events["s"]!!.copy(title = "Later", start = "2026-12-21T10:00", end = "2026-12-21T11:00"), Scope.FOLLOWING, "2026-12-21T10:00") }
    val marks = repo.state.value.marks
    val rest = events.values.single { it.title == "Later" && it.seriesId == null }
    assertEquals(setOf("s", rest.id), marks.keys)
    assertEquals(MarkIcon.NIGHT, repo.state.value.markOf(rest)?.icon)
    // Sent to the server, and there again after a restart.
    val sent = run { dirty(50) }
    assertEquals(2, sent.rows.marks.size)
    assertTrue(""""icon":"night"""" in Rows.Marks.toJson(sent.rows.marks.first()).toString())
    receive(RowSet(marks = listOf(Rows.Marks.put(EventMark("s", MarkIcon.NONE, "", now + 5000)))), sent)
    assertEquals(0, run { dirty(50) }.rows.marks.size)
    val again = CalendarRepository(db).also { runBlocking { it.load() } }.state.value
    assertEquals(listOf(MarkIcon.NONE, MarkIcon.NIGHT), listOf(again.marks["s"]?.icon, again.marks[rest.id]?.icon))
    assertNull(again.markOf(again.event("s")!!))
  }

  @Test fun calendarsChangeOnlyWhatTheyMay() {
    run { changeCalendar("google") { it.copy(visible = false, color = "#000000", position = 9, error = "x", isDefault = true) } }
    val g = repo.state.value.calendar("google")!!
    assertEquals(google.copy(visible = false, color = "#000000", updatedAt = g.updatedAt), g)
    val other = run { createCalendar("Private", "#1f4a93") }
    run { setDefaultCalendar(other.id) }
    assertEquals(other.id, repo.state.value.defaultCalendar!!.id)
    assertEquals(1, repo.state.value.calendars.count { it.isDefault })
    run { createEvent(event("e", "2026-12-24T10:00")) }
    assertTrue(run { deleteCalendar("own") } is Saved.Done)
    assertTrue(events.isEmpty())
    val dirty = run { dirty(10) }.rows
    assertTrue("the server empties the calendar itself", dirty.events.isEmpty())
    assertTrue(dirty.calendars.any { it is Change.Delete && it.id == "own" })
  }

  // ---------- Sync ----------

  @Test fun aRowChangedWhileSyncingIsSentAgain() {
    run { createEvent(event("e", "2026-12-24T10:00")) }
    val sent = run { dirty(10) }
    // The clock has not even moved.
    run { updateEvent("e", events["e"]!!.copy(title = "newer")) }
    receive(rows(events = listOf(sent.rows.events.single().let { (it as Change.Put).row })), sent)
    assertEquals("newer", events["e"]!!.title)
    assertEquals("newer", (run { dirty(10) }.rows.events.single() as Change.Put).row.title)
  }

  @Test fun theNewestWinsAndTombstonesDelete() {
    receive(rows(events = listOf(event("e", "2026-12-24T10:00"), event("f", "2026-12-24T10:00"))))
    run { updateEvent("e", events["e"]!!.copy(title = "mine")) }
    val old = event("e", "2026-12-24T10:00").copy(title = "old", updatedAt = 5)
    receive(rows(events = listOf(old)))
    assertEquals("mine", events["e"]!!.title)
    receive(rows(events = listOf(old.copy(title = "theirs", updatedAt = now + 1000))))
    assertEquals("theirs", events["e"]!!.title)
    assertTrue(run { dirty(10) }.isEmpty)
    // Our next change is newer, although our clock is behind.
    run { updateEvent("e", events["e"]!!.copy(title = "mine again")) }
    assertEquals(now + 1001, events["e"]!!.updatedAt)
    receive(RowSet(events = listOf(Change.Delete("f", 9))))
    assertEquals(setOf("e"), events.keys)
    receive(RowSet(calendars = listOf(Change.Delete("google", 9), Change.Delete("own", now + 5000))))
    assertTrue(events.isEmpty())
    assertTrue(repo.state.value.calendars.isEmpty())
  }

  @Test fun aCleanRowTakesTheServersVersionWhateverItsAge() {
    // A rejected change: the server answers with what it has, which is older than what was sent.
    receive(rows(events = listOf(weekly)))
    run { updateEvent("s", weekly.copy(title = "refused")) }
    val sent = run { dirty(10) }
    receive(rows(events = listOf(weekly)), sent)
    assertEquals("s", events["s"]!!.title)
    assertTrue(run { dirty(10) }.isEmpty)
  }

  @Test fun sendsCalendarsFirstAndSeriesBeforeTheirRows() {
    receive(rows(events = listOf(weekly)))
    run { updateEvent("s", weekly, Scope.THIS, "2026-12-14T10:00") }
    now += 1000
    run { updateEvent("s", weekly.copy(title = "x"), Scope.ALL) }
    run { createCalendar("Private", "#1f4a93") }
    val dirty = run { dirty(10) }.rows
    assertEquals(1, dirty.calendars.size)
    assertEquals(listOf("s", "new1"), dirty.events.map { it.id })
    assertEquals(2, run { dirty(2) }.size)
  }

  @Test fun anAnswerForTheAccountBeforeIsNotStored() {
    val sent = run { dirty(10) }
    run { clear() }
    receive(rows(listOf(own)), sent, cursor = 9)
    assertEquals("only its own first one", listOf("new1"), repo.state.value.calendars.map { it.id })
    assertEquals(0L, run { cursor() })
  }

  @Test fun aNameTheServerWouldRefuseIsNotStored() {
    val long = "n".repeat(101)
    assertTrue(run { changeCalendar("own") { it.copy(name = long) } } is Saved.Refused)
    assertTrue(runCatching { run { createCalendar(long, "#1f4a93") } }.isFailure)
    assertEquals(listOf("Calendar", "Work"), repo.state.value.calendars.map { it.name })
    assertTrue(run { dirty(10) }.isEmpty)
  }

  @Test fun settingsAreKept() {
    run { applySync(dirty(0), Remote(RowSet(), CalendarSettings("Asia/Tehran"), 2)) }
    run { setWeekStart(WeekStart.SATURDAY) }
    // The server doesn't know yet: its old one doesn't count.
    run { applySync(dirty(0), Remote(RowSet(), CalendarSettings("Asia/Tehran"), 3)) }
    assertEquals(WeekStart.SATURDAY, run { weekStartToSend() })
    val again = CalendarRepository(db)
    runBlocking { again.load() }
    assertEquals(WeekStart.SATURDAY, again.state.value.settings.weekStart)
    assertEquals(5, again.state.value.settings.weekStart.day)
  }

  @Test fun aReminderIsDoneAndAgainToBeDoneWhenMoved() {
    receive(rows(events = listOf(reminder("r", "2026-12-24T10:00"), event("e", "2026-12-24T10:00"))))
    assertEquals(now, run { setDone("r", null, true) }.event().doneAt)
    assertEquals("a new title leaves it done", now, run { updateEvent("r", events["r"]!!.copy(title = "x")) }.event().doneAt)
    val moved = Draft.withStart(events["r"]!!, "2026-12-25T10:00")
    assertNull(run { updateEvent("r", moved, opened = events["r"]) }.event().doneAt)
    run { setDone("r", null, true) }
    assertNull("a repeating one is done one at a time", run { updateEvent("r", events["r"]!!.copy(rrule = "FREQ=DAILY")) }.event().doneAt)
    assertTrue(run { setDone("e", null, true) } is Saved.Refused)
    assertTrue(run { createEvent(reminder("", "2026-12-24T10:00").copy(end = "2026-12-24T11:00")) } is Saved.Refused)
  }

  @Test fun oneOccurrenceOfARepeatingReminderIsDone() {
    receive(rows(events = listOf(reminder("r", "2026-12-07T10:00", "FREQ=DAILY"))))
    val row = run { setDone("r", "2026-12-08T10:00", true) }.event()
    assertEquals("r" to "2026-12-08T10:00", row.seriesId to row.originalStart)
    assertEquals(now, row.doneAt)
    assertNull(events["r"]!!.doneAt)
    assertEquals(row.id, run { setDone("r", "2026-12-08T10:00", false) }.event().id)
    assertNull(events[row.id]!!.doneAt)
  }
}
