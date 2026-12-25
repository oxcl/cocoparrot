package app.coco.calendar.alarm

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import app.coco.calendar.at
import app.coco.calendar.birthdays
import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventCalendar
import app.coco.calendar.core.Person
import app.coco.calendar.core.Response
import app.coco.calendar.core.Scope
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Remote
import app.coco.calendar.event
import app.coco.calendar.google
import app.coco.calendar.own
import app.coco.calendar.reminder
import app.coco.calendar.rows
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.RungFor
import app.coco.core.store.AndroidSqlDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.TimeZone

/** The alerts on the shared alarm engine, on a simulated Android with its own SQLite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EventAlarmsTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))
  private val zoneBefore = TimeZone.getDefault()
  private var now = at("2026-12-24T08:00")
  private val db by lazy { AndroidSqlDb(context, "test.db", LocalDb.VERSION, LocalDb.SCHEMA) }
  private lateinit var repo: CalendarRepository
  private var done = 0
  private var next: Long? = null

  private val ten = own.copy(alerts = listOf(Alert(10)), allDayAlerts = listOf(Alert(-540)))
  private val meeting = event("m", "2026-12-24T15:00", "2026-12-24T16:00")

  @Before fun start() {
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    repo = CalendarRepository(db, { now })
    CocoAlarms.install(context, calendarAlarms(context, { repo }, { db }, AppReminders(context) { now }, CoroutineScope(Dispatchers.Unconfined), onDone = { done++ }, onNext = { next = it }) { now })
  }

  @After fun zone() = TimeZone.setDefault(zoneBefore)

  private fun receive(calendars: List<EventCalendar>, vararg events: Event) = runBlocking { repo.applySync(repo.dirty(0), Remote(rows(calendars, events.toList()), null, 1)) }

  /** What is showing at a time of 24 December. */
  private fun shown(time: String): List<Notification> {
    now = at(if (time.length == 5) "2026-12-24T$time" else time)
    runBlocking { CocoAlarms.refresh() }
    return notifications.allNotifications
  }

  private fun titles(time: String) = shown(time).map { it.extras.getString(Notification.EXTRA_TITLE)!! }
  private fun wakeAt() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.singleOrNull()?.triggerAtMs

  @Test fun ringsTenMinutesBeforeUntilTheEnd() {
    receive(listOf(ten), meeting.copy(location = "Room 2"))
    assertEquals(emptyList<String>(), titles("14:49"))
    assertEquals(at("2026-12-24T14:50"), wakeAt())
    val n = shown("14:50").single()
    assertEquals("m", n.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("In 10 minutes · 15:00–16:00 · Room 2", shown("14:50").single().extras.getString(Notification.EXTRA_TEXT)!!.replace("3:00 PM–4:00 PM", "15:00–16:00"))
    assertEquals(listOf("Dismiss", "Snooze 10 min"), n.actions.map { it.title.toString() })
    val open = shadowOf(n.contentIntent).savedIntent
    assertEquals("cococalendar://event/m", open.dataString)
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
    assertEquals("Tomorrow · 25–27 December · 4–6 Dey", shown("18:00").single().extras.getString(Notification.EXTRA_TEXT))
    assertEquals(1, titles("2026-12-25T08:59").size)
    assertEquals("the evening's and the morning's", 2, titles("2026-12-25T09:00").size)
    assertEquals(0, titles("2026-12-26T00:00").size)
  }

  @Test fun withoutALengthItRingsHalfAnHour() {
    receive(listOf(ten), event("p", "2026-12-24T15:00"))
    assertEquals(1, titles("15:29").size)
    assertEquals(0, titles("15:30").size)
  }

  @Test fun aSnoozePastTheEndStillRings() {
    receive(listOf(ten.copy(alerts = listOf(Alert(0, AlarmStyle.ALARM)))), event("m", "2026-12-24T15:00", "2026-12-24T15:05"))
    assertEquals(1, titles("15:00").size)
    runBlocking { CocoAlarms.snooze(ring) }
    assertEquals(0, titles("15:06").size)
    assertEquals(at("2026-12-24T15:10"), wakeAt())
    assertEquals(listOf("m"), titles("15:10"))
  }

  @Test fun aSnoozedEventThatIsDeletedOrMovedStaysQuiet() {
    receive(listOf(ten.copy(alerts = listOf(Alert(0, AlarmStyle.ALARM)))), event("m", "2026-12-24T15:00", "2026-12-24T15:05"), event("n", "2026-12-24T15:00", "2026-12-24T15:05"))
    assertEquals(2, titles("15:00").size)
    runBlocking {
      CocoAlarms.snooze(ring)
      CocoAlarms.snooze(ring.replaceFirst("m|", "n|"))
      repo.deleteEvent("m")
      repo.updateEvent("n", repo.state.value.event("n")!!.copy(start = "2026-12-25T15:00", end = "2026-12-25T15:05"))
    }
    assertEquals(0, titles("15:10").size)
  }

  private val ring get() = "m|${at("2026-12-24T15:00")}|0|alarm"

  @Test fun ownAlertsReplaceTheProvidersForTheWholeSeries() {
    val calendar = google.copy(alerts = listOf(Alert(60)))
    val a = event("a", "2026-12-24T15:00", "2026-12-24T16:00", calendarId = "google").copy(seriesId = "gs")
    receive(listOf(calendar), a)
    runBlocking { repo.setOwnAlerts(a, listOf(Alert(5, AlarmStyle.ALARM))) }
    assertEquals(0, titles("14:30").size)
    assertEquals(CocoAlarms.CHANNEL_ALARM, shown("14:55").single().channelId)
    runBlocking { repo.setOwnAlerts(a, emptyList()) }
    assertEquals(0, titles("14:56").size)
    assertNull(wakeAt())
  }

  @Test fun hiddenDeclinedAndCancelledStaySilent() {
    receive(listOf(ten, google.copy(visible = false, alerts = listOf(Alert(10)))), meeting.copy(response = Response.DECLINED), event("h", "2026-12-24T15:00", "2026-12-24T16:00", calendarId = "google"))
    assertEquals(0, titles("14:55").size)
    assertNull(wakeAt())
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
    assertEquals(at("2026-12-24T09:00"), wakeAt())
    val n = shown("09:00").single()
    assertEquals("Sara · turns 36", n.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("without Coco Birthday here it is Calendar's", Icon.TYPE_RESOURCE, n.smallIcon.type)
    assertNull(n.getLargeIcon())
    assertEquals("Today · 24 December · 3 Dey · Planned present: a scarf", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    assertEquals(emptyList<Any>(), runBlocking { repo.agenda() }.between(at("2026-12-24T00:00"), at("2026-12-25T00:00")))
    // The next year, some days ahead.
    val pm = shadowOf(context.packageManager)
    pm.addDrawableResolution(EventAlarms.BIRTHDAY_APP, 7, ColorDrawable(Color.WHITE))
    pm.installPackage(PackageInfo().apply {
      packageName = EventAlarms.BIRTHDAY_APP
      applicationInfo = ApplicationInfo().apply { packageName = EventAlarms.BIRTHDAY_APP; nonLocalizedLabel = "Coco Birthday"; metaData = Bundle().apply { putInt(RungFor.SMALL_ICON, 7) } }
    })
    pm.setApplicationIcon(EventAlarms.BIRTHDAY_APP, ColorDrawable(Color.RED))
    val ahead = shown("2027-12-21T09:00").single()
    assertEquals("Coco Birthday", ahead.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
    assertEquals(Icon.TYPE_BITMAP, ahead.smallIcon.type)
    assertNotNull(ahead.getLargeIcon())
    assertEquals("Sara · turns 37", ahead.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("In 3 days · 24 December · 3 Dey · Planned present: a scarf", ahead.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
  }

  @Test fun theSameEventRingsOnceAndStaysDismissed() {
    val copy = meeting.copy(id = "copy", calendarId = "google")
    receive(listOf(ten, google.copy(alerts = listOf(Alert(10)))), meeting, copy)
    assertEquals(1, titles("14:50").size)
    val key = "m|${at("2026-12-24T15:00")}|10|notification"
    runBlocking { CocoAlarms.dismiss(key) }
    // Ours goes; the other copy is the same event.
    runBlocking { repo.deleteEvent("m") }
    assertEquals(0, titles("14:52").size)
  }

  @Test fun oneOccurrenceOfASeriesAtATime() {
    receive(listOf(ten), event("s", "2026-12-23T15:00", "2026-12-23T16:00", "FREQ=DAILY"))
    runBlocking { repo.updateEvent("s", event("moved", "2026-12-24T17:00", "2026-12-24T18:00"), Scope.THIS, "2026-12-24T15:00") }
    assertEquals(0, titles("14:55").size)
    assertEquals(at("2026-12-24T16:50"), wakeAt())
    val n = shown("16:50").single()
    assertEquals("cococalendar://event/s?at=2026-12-24T15%3A00", shadowOf(n.contentIntent).savedIntent.dataString)
    assertEquals(0, titles("18:00").size)
    assertEquals(at("2026-12-25T14:50"), wakeAt())
  }

  @Test fun joinOpensTheMeetingAndEndsTheReminder() {
    receive(listOf(ten.copy(alerts = listOf(Alert(10, AlarmStyle.NAG)))), meeting.copy(notes = "https://meet.google.com/abc"))
    val n = shown("14:50").single()
    assertEquals(listOf("Dismiss", "Snooze 10 min", "Join"), n.actions.map { it.title.toString() })
    runBlocking { CocoAlarms.answer("m|${at("2026-12-24T15:00")}|10|nag", EventAlarms.JOIN) }
    val opened = shadowOf(context).nextStartedActivity
    assertEquals(Intent.ACTION_VIEW to "https://meet.google.com/abc", opened.action to opened.dataString)
    val left = notifications.allNotifications.single()
    assertEquals("Tap to join", left.extras.getString(Notification.EXTRA_TITLE))
    assertNotNull(left.contentIntent)
    assertEquals("no nagging any more", listOf("Tap to join"), titles("15:05"))
  }

  @Test fun aReminderRingsUntilItIsDone() {
    receive(listOf(ten), reminder("r", "2026-12-24T15:00"))
    val n = shown("15:00").single()
    assertEquals(listOf("Done", "Snooze 10 min"), n.actions.map { it.title.toString() })
    assertEquals("the calendar's own alerts are for events", 0, titles("14:59").size)
    assertEquals("a day later it still waits", 1, titles("2026-12-25T14:00").size)
    runBlocking { CocoAlarms.answer("r|${at("2026-12-24T15:00")}|0|nag", EventAlarms.DONE) }
    assertEquals(now, repo.state.value.event("r")!!.doneAt)
    assertEquals(1, done)
    assertEquals(0, titles("2026-12-25T14:05").size)
    assertNull(wakeAt())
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
    assertEquals(1, titles("15:00").size)
    runBlocking { CocoAlarms.answer("r|${at("2026-12-24T15:00")}|0|nag", EventAlarms.DONE) }
    assertEquals(0, titles("15:20").size)
    assertEquals(at("2026-12-25T15:00"), wakeAt())
    assertEquals("the server is told the same", wakeAt(), next)
  }
}
