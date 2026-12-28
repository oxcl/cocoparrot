package app.coco.calendar.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.coco.calendar.at
import app.coco.calendar.birthdays
import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.Person
import app.coco.calendar.core.Response
import app.coco.calendar.core.Scope
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.reminder
import app.coco.calendar.rows
import app.coco.core.alarm.AlarmStyle
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppReminder
import app.coco.core.handover.LinkJson
import app.coco.core.store.AndroidSqlDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.TimeZone

/** What Coco Cloud gets to ring, looked at as it does: what is due at a time, and what comes next. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EventRemindersTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val zoneBefore = TimeZone.getDefault()
  private var now = at("2026-12-24T08:00")
  private val db by lazy { AndroidSqlDb(context, "test.db", LocalDb.VERSION, LocalDb.SCHEMA) }
  private lateinit var repo: CalendarRepository
  private lateinit var source: EventReminders
  private var done = 0

  private val ten = own.copy(alerts = listOf(Alert(10)), allDayAlerts = listOf(Alert(-540)))
  private val meeting = event("m", "2026-12-24T15:00", "2026-12-24T16:00")

  @Before fun start() {
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
    repo = CalendarRepository(db, { now })
    source = EventReminders(context, { repo }, onDone = { done++ })
  }

  @After fun zone() = TimeZone.setDefault(zoneBefore)

  private fun receive(calendars: List<EventCalendar>, vararg events: Event) = runBlocking { repo.applySync(repo.dirty(0), Remote(rows(calendars, events.toList()), null, 1)) }

  private fun list() = runBlocking { source.reminders(now) }

  /** What rings at a time of 24 December. */
  private fun shown(time: String): List<AppReminder> {
    now = at(if (time.length == 5) "2026-12-24T$time" else time)
    return list().filter { r -> r.times.any { it.dueAt <= now && now < it.until } }
  }

  private fun titles(time: String) = shown(time).map { it.title }
  private fun next() = list().flatMap { r -> r.times.map { it.dueAt } }.filter { it > now }.minOrNull()
  private fun away(r: AppReminder) = r.begins!!.away(now, ZoneId.systemDefault())
  private fun answer(r: AppReminder, button: String) = runBlocking { source.onAnswers(listOf(AppAnswer(r.id, r.times.single().dueAt, button, now))) }

  @Test fun ringsTenMinutesBeforeUntilTheEnd() {
    receive(listOf(ten), meeting.copy(location = "Room 2"))
    assertEquals(emptyList<String>(), titles("14:49"))
    assertEquals(at("2026-12-24T14:50"), next())
    val n = shown("14:50").single()
    assertEquals("In 10 minutes", away(n))
    assertEquals("15:00–16:00 · Room 2", n.text.replace("3:00 PM–4:00 PM", "15:00–16:00"))
    assertEquals(emptyList<Any>(), n.buttons)
    assertEquals("cococalendar://event/m", n.link)
    assertEquals(1, titles("15:59").size)
    assertEquals(emptyList<String>(), titles("16:00"))
  }

  @Test fun theFirstSyncIsSilentAndAnAccountConnectedLaterToo() {
    now = at("2026-12-24T14:55")
    val tomorrow = event("t", "2026-12-25T15:00")
    receive(listOf(ten), meeting, tomorrow)
    assertEquals(emptyList<String>(), titles("14:55"))
    receive(listOf(google.copy(alerts = listOf(Alert(30)))), event("g", "2026-12-24T15:10", "2026-12-24T16:00", calendarId = "google"))
    assertEquals(emptyList<String>(), titles("14:56"))
    assertEquals("what comes later rings", listOf("t"), titles("2026-12-25T14:50"))
  }

  @Test fun anAlertThatHadPassedWhenTheEventWasMadeIsSilent() {
    receive(listOf(ten))
    now = at("2026-12-24T14:55")
    runBlocking { repo.createEvent(meeting) }
    assertEquals(emptyList<String>(), titles("14:56"))
    // One made elsewhere in time, that comes a little late.
    receive(emptyList(), event("late", "2026-12-24T15:05", "2026-12-24T16:00").copy(createdAt = at("2026-12-24T14:00")))
    assertEquals(listOf("late"), titles("14:57"))
  }

  @Test fun anAlertAddedForATimeThatPassedIsSilent() {
    receive(listOf(ten.copy(alerts = emptyList())), meeting)
    assertEquals(emptyList<String>(), titles("14:55"))
    runBlocking { repo.updateEvent("m", meeting.copy(alerts = listOf(Alert(60), Alert(2)))) }
    assertEquals(emptyList<String>(), titles("14:56"))
    assertEquals(1, titles("14:58").size)
    // Editing the title of what is ringing doesn't silence it.
    runBlocking { repo.updateEvent("m", repo.state.value.event("m")!!.copy(title = "new")) }
    assertEquals(1, titles("14:59").size)
  }

  @Test fun allDayEventsRingInTheMorningUntilTheEndOfTheFirstDay() {
    receive(listOf(ten.copy(allDayAlerts = listOf(Alert(-540), Alert(360)))), event("d", "2026-12-25", "2026-12-28"))
    assertEquals(emptyList<String>(), titles("17:59"))
    assertEquals("Tomorrow · 25–27 December · 4–6 Dey", shown("18:00").single().let { "${away(it)} · ${it.text}" })
    assertEquals(1, titles("2026-12-25T08:59").size)
    assertEquals("the evening's and the morning's", 2, titles("2026-12-25T09:00").size)
    assertEquals(0, titles("2026-12-26T00:00").size)
  }

  @Test fun withoutALengthItRingsHalfAnHour() {
    receive(listOf(ten), event("p", "2026-12-24T15:00"))
    assertEquals(1, titles("15:29").size)
    assertEquals(0, titles("15:30").size)
  }

  /** Snoozed past its end it still rings, so Coco Cloud has to have it. */
  @Test fun whatIsOverStaysForADay_unlessItIsDeletedOrMoved() {
    receive(listOf(ten.copy(alerts = listOf(Alert(0, AlarmStyle.ALARM)))), event("m", "2026-12-24T15:00", "2026-12-24T15:05"), event("n", "2026-12-24T15:00", "2026-12-24T15:05"))
    assertEquals(0, titles("15:06").size)
    val due = at("2026-12-24T15:00")
    fun there() = list().filter { it.times.single().dueAt == due }.map { it.title }
    assertEquals(listOf("m", "n"), there())
    now += 23 * 3_600_000L
    assertEquals(listOf("m", "n"), there())
    runBlocking {
      repo.deleteEvent("m")
      repo.updateEvent("n", repo.state.value.event("n")!!.copy(start = "2026-12-25T15:00", end = "2026-12-25T15:05"))
    }
    assertEquals(emptyList<String>(), there())
    now += 48 * 3_600_000L
    assertEquals(emptyList<AppReminder>(), list())
  }

  @Test fun ownAlertsReplaceTheProvidersForTheWholeSeries() {
    val calendar = google.copy(alerts = listOf(Alert(60)))
    val a = event("a", "2026-12-24T15:00", "2026-12-24T16:00", calendarId = "google").copy(seriesId = "gs")
    receive(listOf(calendar), a)
    runBlocking { repo.setOwnAlerts(a, listOf(Alert(5, AlarmStyle.ALARM))) }
    assertEquals(0, titles("14:30").size)
    assertEquals(AlarmStyle.ALARM, shown("14:55").single().rule.style)
    runBlocking { repo.setOwnAlerts(a, emptyList()) }
    assertEquals(0, titles("14:56").size)
    assertNull(next())
  }

  @Test fun hiddenDeclinedAndCancelledStaySilent() {
    receive(listOf(ten, google.copy(visible = false, alerts = listOf(Alert(10)))), meeting.copy(response = Response.DECLINED), event("h", "2026-12-24T15:00", "2026-12-24T16:00", calendarId = "google"))
    assertEquals(0, titles("14:55").size)
    assertNull(next())
    // Shown again: what had passed stays silent.
    runBlocking { repo.changeCalendar("google") { it.copy(visible = true) } }
    assertEquals(0, titles("14:56").size)
  }

  /** As the server sends them: the alerts are Coco Birthday's. */
  @Test fun birthdaysRingWithWhatIsPlanned_alsoWhileTheirCalendarIsHidden() {
    val sara = event("Sara", "1990-12-24", "1990-12-25", "RSCALE=GREGORIAN;FREQ=YEARLY;SKIP=BACKWARD;BYMONTH=12;BYMONTHDAY=24", "birthdays")
      .copy(person = Person("birthday", "", "gregorian", 12, 24, 1990), alerts = listOf(Alert(3 * 1440 - 540), Alert(-540)), notes = "Planned present: a scarf")
    receive(listOf(own, birthdays.copy(visible = false)), sara)
    assertEquals(0, shown("08:00").size)
    assertEquals(at("2026-12-24T09:00"), next())
    val n = shown("09:00").single()
    assertEquals("Sara · turns 36", n.title)
    assertEquals("Today · 24 December · 3 Dey · Planned present: a scarf", "${away(n)} · ${n.text}")
    assertEquals(EventReminders.BIRTHDAY_APP, n.looksLike)
    assertEquals(emptyList<Any>(), runBlocking { repo.agenda() }.between(at("2026-12-24T00:00"), at("2026-12-25T00:00")))
    // The next year, some days ahead.
    val ahead = shown("2027-12-21T09:00").single()
    assertEquals("Sara · turns 37", ahead.title)
    assertEquals("In 3 days · 24 December · 3 Dey · Planned present: a scarf", "${away(ahead)} · ${ahead.text}")
  }

  @Test fun theSameEventRingsOnce_underTheSameNameWhicheverCopyIsLeft() {
    val copy = meeting.copy(id = "copy", calendarId = "google")
    receive(listOf(ten, google.copy(alerts = listOf(Alert(10)))), meeting, copy)
    val first = shown("14:50").single()
    runBlocking { repo.deleteEvent("m") }
    // So Coco Cloud knows that it was dismissed.
    assertEquals(first.id to first.times, shown("14:52").single().let { it.id to it.times })
  }

  @Test fun oneOccurrenceOfASeriesAtATime() {
    receive(listOf(ten), event("s", "2026-12-23T15:00", "2026-12-23T16:00", "FREQ=DAILY"))
    runBlocking { repo.updateEvent("s", event("moved", "2026-12-24T17:00", "2026-12-24T18:00"), Scope.THIS, "2026-12-24T15:00") }
    assertEquals(0, titles("14:55").size)
    assertEquals(at("2026-12-24T16:50"), next())
    val n = shown("16:50").single()
    assertEquals("cococalendar://event/s?at=2026-12-24T15%3A00", n.link)
    assertEquals(0, titles("18:00").size)
    assertEquals(at("2026-12-25T14:50"), next())
  }

  @Test fun aMeetingCanBeJoined() {
    receive(listOf(ten.copy(alerts = listOf(Alert(10, AlarmStyle.NAG)))), meeting.copy(notes = "https://meet.google.com/abc"))
    assertEquals(listOf("Join" to "https://meet.google.com/abc"), shown("14:50").single().buttons.map { it.label to it.link })
  }

  @Test fun aReminderRingsUntilItIsDone() {
    receive(listOf(ten), reminder("r", "2026-12-24T15:00"))
    val n = shown("15:00").single()
    assertEquals(listOf("Done"), n.buttons.map { it.label })
    assertEquals("the calendar's own alerts are for events", 0, titles("14:59").size)
    assertEquals("a day later it still waits", 1, titles("2026-12-25T14:00").size)
    answer(n, EventReminders.DONE)
    assertEquals(now, repo.state.value.event("r")!!.doneAt)
    assertEquals(1, done)
    assertEquals(0, titles("2026-12-25T14:05").size)
    assertNull(next())
  }

  @Test fun doneOnAnotherPhoneStopsItHere() {
    val r = reminder("r", "2026-12-24T15:00", style = AlarmStyle.ALARM)
    receive(listOf(ten), r)
    assertEquals(1, titles("15:00").size)
    receive(emptyList(), r.copy(doneAt = now, updatedAt = now))
    assertEquals(0, titles("15:01").size)
  }

  @Test fun oneOccurrenceOfAReminderIsDoneAtATime() {
    receive(listOf(ten), reminder("r", "2026-12-24T15:00", "FREQ=DAILY"))
    answer(shown("15:00").single(), EventReminders.DONE)
    assertEquals(0, titles("15:20").size)
    assertEquals(at("2026-12-25T15:00"), next())
  }

  /** Of a full calendar the soonest are handed over, small enough for a call between two apps. */
  @Test fun aFullCalendarStillFitsInOneCall() {
    receive(listOf(ten), *Array(20) { event("s$it", "2026-12-01T%02d:00".format(it), rrule = "FREQ=DAILY").copy(location = "Somewhere in a room with a long name", alerts = listOf(Alert(10), Alert(60))) })
    val all = list()
    assertEquals(500, all.size)
    assertTrue(all.last().times.single().dueAt > now + 10 * 86_400_000L)
    val chars = all.sumOf { LinkJson.encodeToString(AppReminder.serializer(), it).length }
    assertTrue("$chars", chars < 300_000)
  }
}
