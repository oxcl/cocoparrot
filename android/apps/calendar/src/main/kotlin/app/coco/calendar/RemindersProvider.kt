package app.coco.calendar

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.coco.calendar.core.Alert
import app.coco.calendar.core.Event
import app.coco.calendar.core.EventKind
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.Saved
import app.coco.calendar.data.SyncWorker
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.CocoAuth
import app.coco.core.common.CocoApps
import app.coco.core.reminders.CalendarReminders
import app.coco.core.reminders.NewReminder
import app.coco.core.reminders.ReminderWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The way in for the other Coco apps on this phone, without internet (`core:reminders`, docs/calendar/API.md). Open to every app
 * because they can't be named here; it answers only those signed with the same key.
 */
class RemindersProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val context = context ?: return null
    val caller = callingPackage ?: return null
    if (!CocoApps.isOurs(context, caller)) {
      Log.w("CocoCalendar", "$caller isn't a Coco app: no reminders for it")
      return null
    }
    return runBlocking {
      // A call can arrive before Application.onCreate is through; it runs on the main thread.
      withContext(Dispatchers.Main) {}
      val app = context.applicationContext as CalendarApp
      if (!CocoAuth.account.isSignedIn) return@runBlocking refused("Sign in to Coco Calendar first")
      val answer = answerReminders(app.repo, method, arg)
      if (answer.containsKey(CalendarReminders.ID)) {
        // Before the answer: afterwards Android may put this app to sleep, with the alarm not set.
        CocoAlarms.refresh()
        SyncWorker.request(app)
      }
      answer
    }
  }

  // It holds no rows.
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
  override fun getType(uri: Uri) = null
  override fun insert(uri: Uri, values: ContentValues?) = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}

private fun refused(why: String) = Bundle().apply { putString(CalendarReminders.ERROR, why) }

/** What a call asks for, done in [repo]. */
internal suspend fun answerReminders(repo: CalendarRepository, method: String, arg: String?): Bundle {
  val saved = when (method) {
    CalendarReminders.ADD -> {
      val new = ReminderWire.read(arg) ?: return refused("This is not a reminder")
      repo.load()
      repo.createEvent(eventOf(new, repo.state.value.defaultCalendar?.id ?: return refused("Open Coco Calendar once while online, so that it has your calendars")))
    }
    CalendarReminders.DONE, CalendarReminders.NOT_DONE -> repo.setDone(arg.orEmpty(), null, method == CalendarReminders.DONE)
    CalendarReminders.DELETE -> {
      repo.load()
      if (repo.state.value.event(arg.orEmpty())?.isReminder != true) return refused("This reminder is no longer there")
      repo.deleteEvent(arg.orEmpty())
    }
    else -> return refused("Coco Calendar can't do that")
  }
  return when (saved) {
    is Saved.Done -> Bundle().apply { putString(CalendarReminders.ID, saved.event?.id ?: arg) }
    is Saved.Refused -> refused(saved.reason)
  }
}

private fun eventOf(new: NewReminder, calendarId: String) = Event(
  calendarId = calendarId, kind = EventKind.REMINDER, title = new.title.trim(), notes = new.notes, start = new.at, end = new.at,
  timeZone = new.timeZone, rrule = new.rrule, busy = false,
  alerts = new.alerts.map { Alert(it.before, AlarmStyle.of(it.style.wire)!!) }.ifEmpty { Event.REMINDER_ALERTS },
)
