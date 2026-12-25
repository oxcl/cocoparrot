package app.coco.calendar

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Remote
import app.coco.core.alarm.AlarmStyle
import app.coco.core.reminders.CalendarReminders
import app.coco.core.reminders.NewReminder
import app.coco.core.reminders.ReminderAlert
import app.coco.core.reminders.ReminderStyle
import app.coco.core.reminders.ReminderWire
import app.coco.core.store.AndroidSqlDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What another Coco app on the phone can do here without internet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemindersProviderTest {
  private val repo = CalendarRepository(AndroidSqlDb(ApplicationProvider.getApplicationContext(), "test.db", LocalDb.VERSION, LocalDb.SCHEMA, LocalDb.UPGRADES), { 1_000L }) { ids.removeFirstOrNull() ?: "new" }
  private val ids = ArrayDeque<String>()
  private val stove = NewReminder("Turn off the stove", "2026-12-24T17:00", alerts = listOf(ReminderAlert(0, ReminderStyle.ALARM)), timeZone = BERLIN)

  private fun calendars() = runBlocking { repo.applySync(repo.dirty(0), Remote(rows(listOf(google, own)), null, 1)) }
  private fun ask(method: String, arg: String?) = runBlocking { answerReminders(repo, method, arg) }
  private fun add(r: NewReminder) = ask(CalendarReminders.ADD, ReminderWire.json.encodeToString(NewReminder.serializer(), r))
  private val stored: Event? get() = repo.state.value.event("new")

  @Test fun addsAReminderThatWaitsToBeSynced() {
    calendars()
    assertEquals("new", add(stove).getString(CalendarReminders.ID))
    val e = stored!!
    assertTrue(e.isReminder)
    assertEquals("own", e.calendarId)
    assertEquals("2026-12-24T17:00" to "2026-12-24T17:00", e.start to e.end)
    assertEquals(listOf(Alert(0, AlarmStyle.ALARM)), e.alerts)
    assertTrue(!runBlocking { repo.dirty(1) }.isEmpty)
  }

  @Test fun marksItDoneAndDeletesIt() {
    calendars()
    add(stove)
    ask(CalendarReminders.DONE, "new")
    assertNotNull(stored!!.doneAt)
    ask(CalendarReminders.NOT_DONE, "new")
    assertNull(stored!!.doneAt)
    assertEquals("new", ask(CalendarReminders.DELETE, "new").getString(CalendarReminders.ID))
    assertNull(stored)
  }

  @Test fun worksInAnAppThatWasNeverOpened() {
    ids += "first"
    assertEquals("new", add(stove).getString(CalendarReminders.ID))
    assertEquals("first", stored!!.calendarId)
    assertEquals("Calendar", repo.state.value.defaultCalendar!!.name)
  }

  @Test fun saysWhyNot() {
    fun why(b: android.os.Bundle) = b.getString(CalendarReminders.ERROR)
    calendars()
    assertNotNull(why(add(stove.copy(at = "tomorrow"))))
    assertNotNull(why(add(stove.copy(rrule = "whenever"))))
    assertNotNull(why(ask(CalendarReminders.ADD, "{}")))
    assertNotNull(why(ask("steal", null)))
    assertNotNull(why(ask(CalendarReminders.DONE, "gone")))
    runBlocking { repo.createEvent(event("meeting", "2026-12-24T15:00", "2026-12-24T16:00")) }
    assertNotNull("an event is not its to delete", why(ask(CalendarReminders.DELETE, "meeting")))
    assertNotNull(repo.state.value.event("meeting"))
  }
}
