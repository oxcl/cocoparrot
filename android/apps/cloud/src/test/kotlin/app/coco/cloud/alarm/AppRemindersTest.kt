package app.coco.cloud.alarm

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.IntentFilter
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import app.coco.core.alarm.AlarmAction
import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.CocoAlarms
import app.coco.core.alarm.RungFor
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppButton
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
import app.coco.core.handover.Begins
import app.coco.core.handover.Exchange
import app.coco.core.handover.Restart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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

/** What another app wants rung, from its list to its answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppRemindersTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val hour = 3_600_000L
  private var now = 1_798_000_000_000L
  private val start = now
  private val pills = "com.cocoparrot.pills"

  private fun store() = AppReminders(context) { now }
  private fun alarms(store: AppReminders) = RemindersSource(context, store, CoroutineScope(Dispatchers.Unconfined)) { now }

  private fun dose(restart: Restart? = null) = AppReminder(
    "pill:1", "Ibuprofen", "Take 1 tablet", "#336699", "💊", "Time for your pills", AlarmRule(AlarmStyle.ALARM),
    buttons = listOf(AppButton("take", "Taken"), AppButton("skip", "Skip")), restart = restart,
    times = listOf(0, 6, 12).map { AppTime(start + it * hour, start + (it + 2) * hour) },
  )

  private fun list(vararg r: AppReminder, received: List<AppAnswer> = emptyList()) = Exchange("UTC", r.toList(), received)
  private fun hours(s: AppReminders) = s.all().map { (it.time.dueAt - start) / hour }

  @Before fun install() {
    val pm = shadowOf(context.packageManager)
    pm.installPackage(PackageInfo().apply { packageName = pills; applicationInfo = ApplicationInfo().apply { packageName = pills } })
    val main = ComponentName(pills, "$pills.Main")
    pm.addOrUpdateActivity(ActivityInfo().apply { packageName = pills; name = main.className; applicationInfo = ApplicationInfo().apply { packageName = pills } })
    pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
  }

  @Test fun itRings_andSurvivesARestart() = runBlocking {
    store().exchange(pills, list(dose()))
    val a = alarms(store())
    val feed = a.feed(now)
    val key = "$pills|pill:1|$start"
    assertEquals(listOf(key), feed.due.map { it.key })
    assertEquals(start + 6 * hour, feed.nextDueAt)
    val c = a.content(key)!!
    assertEquals(listOf("Ibuprofen", "Take 1 tablet", "Time for your pills"), listOf(c.title, c.text, c.heading))
    assertEquals(listOf("take", "skip"), c.actions.map { it.id })
    assertEquals(pills, c.open.component!!.packageName)
    // Over, but still there for a snooze that ends later.
    now += 3 * hour
    assertTrue(a.feed(now).due.isEmpty())
    assertEquals(start, a.find(key, now)!!.dueAt)
  }

  @Test fun anAnswerWaitsUntilTheAppHasIt() = runBlocking {
    val s = store()
    s.exchange(pills, list(dose(Restart("take", 6 * hour))))
    val a = alarms(s)
    now += hour
    val key = a.feed(now).due.last().key
    a.onAction(key, "take")
    // A second tap, on the other place the button is.
    a.onAction(key, "skip")
    assertEquals(listOf(7L, 13L), hours(s))
    val answer = AppAnswer("pill:1", start, "take", now)
    // The app's list from before it knew: the answer still counts, also after a restart.
    val again = store()
    assertEquals(listOf(answer), again.exchange(pills, list(dose(Restart("take", 6 * hour)))).answers)
    assertEquals(listOf(7L, 13L), hours(again))
    assertTrue(again.exchange(pills, list(dose().copy(times = listOf(AppTime(start + 7 * hour, start + 9 * hour))), received = listOf(answer))).answers.isEmpty())
    assertEquals(listOf(7L), hours(again))
  }

  @Test fun withoutButtonsItIsDismissed_andAnAppThatIsGoneIsForgotten() = runBlocking {
    val s = store()
    s.exchange(pills, list(dose().copy(buttons = emptyList())))
    val a = alarms(s)
    val key = a.feed(now).due.last().key
    assertEquals(listOf(AlarmAction.Dismiss), a.content(key)!!.actions)
    shadowOf(context.packageManager).deletePackage(pills)
    a.prepare(now)
    assertTrue(s.all().isEmpty())
    assertNull(a.content(key))
  }

  @Test fun itLooksLikeTheAppItIsFor() = runBlocking {
    val pm = shadowOf(context.packageManager)
    fun names(icon: Int) = pm.getInternalMutablePackageInfo(pills).applicationInfo!!.run {
      nonLocalizedLabel = "Coco Pills"
      metaData = Bundle().apply { putInt(RungFor.SMALL_ICON, icon) }
    }
    pm.addDrawableResolution(pills, 7, ColorDrawable(Color.WHITE))
    pm.setApplicationIcon(pills, ColorDrawable(Color.RED))
    names(7)
    val s = store()
    s.exchange(pills, list(dose()))
    val a = alarms(s)
    val key = a.feed(now).due.last().key
    val look = a.content(key)!!.rungFor!!
    assertEquals("Coco Pills", look.name)
    assertNotNull(look.smallIcon)
    assertNotNull(look.icon)
    // An app that names no icon: Coco Cloud's in the status bar, but still its own name and picture.
    names(0)
    val without = a.content(key)!!.rungFor!!
    assertEquals("Coco Pills", without.name)
    assertNull(without.smallIcon)
    assertNotNull(without.icon)
    // Pictures that can't be drawn: it is shown all the same.
    val broken = object : ColorDrawable(Color.RED) {
      override fun draw(canvas: Canvas) = error("no picture")
    }
    pm.addDrawableResolution(pills, 8, broken)
    pm.setApplicationIcon(pills, broken)
    names(8)
    val c = a.content(key)!!
    assertEquals("Ibuprofen", c.title)
    assertNull(c.rungFor!!.smallIcon)
    assertNull(c.rungFor!!.icon)
  }

  private val meeting = AppReminder(
    "m|10", "Meeting", "15:00–16:00", "#336699", heading = "Coming up", rule = AlarmRule(AlarmStyle.NAG), begins = Begins(start + hour / 6), link = "cococalendar://event/m",
    buttons = listOf(AppButton("join", "Join", "https://meet.example.com/abc")), times = listOf(AppTime(start, start + hour)),
  )

  /** Snoozed for ten minutes, "In 10 minutes" would be wrong. */
  @Test fun itSaysHowLongUntilThen_asOfNow() = runBlocking {
    val s = store()
    s.exchange(pills, list(meeting))
    val a = alarms(s)
    val key = a.feed(now).due.single().key
    assertEquals("In 10 minutes · 15:00–16:00", a.content(key)!!.text)
    assertEquals(start + hour / 6, a.content(key)!!.at)
    now += hour / 6
    assertEquals("Now · 15:00–16:00", a.content(key)!!.text)
    assertEquals("cococalendar://event/m" to pills, a.content(key)!!.open.let { it.dataString to it.`package` })
    s.exchange(pills, list(meeting.copy(begins = Begins(start, allDay = true))))
    assertEquals("Today · 15:00–16:00" to null, a.content(key)!!.let { it.text to it.at })
  }

  @Test fun aButtonWithALink_opensIt_andTheReminderIsOver() = runBlocking {
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val s = store()
    CocoAlarms.install(context, cloudAlarms(context, s, CoroutineScope(Dispatchers.Unconfined)) { now })
    s.exchange(pills, list(meeting))
    CocoAlarms.refresh()
    val shown = shadowOf(context.getSystemService(NotificationManager::class.java))
    assertEquals(listOf("Dismiss", "Snooze 10 min", "Join"), shown.allNotifications.single().actions.map { it.title.toString() })
    CocoAlarms.answer(s.all().single().key, "join")
    assertEquals("https://meet.example.com/abc", shadowOf(context).nextStartedActivity.dataString)
    assertEquals(listOf("Tap to join"), shown.allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) })
    now += hour / 3
    CocoAlarms.refresh()
    assertEquals("no nagging any more", 1, shown.allNotifications.size)
    assertTrue("the app hears nothing of it", s.exchange(pills, list(meeting)).answers.isEmpty())
  }

  /** Done ten minutes ahead: the alert at the time itself stays silent too, also when the app sleeps. */
  @Test fun anAnswerIsForAllThatIsAboutTheSame() = runBlocking {
    val s = store()
    fun r(id: String, at: Long, thing: String?) = dose().copy(id = id, thing = thing, times = listOf(AppTime(at, at + hour)))
    val all = list(r("a", start, "t"), r("b", start + 2 * hour, "t"), r("c", start + 3 * hour, "other"), r("d", start + 4 * hour, null))
    s.exchange(pills, all)
    alarms(s).onAction(s.all().first().key, "take")
    assertEquals(listOf("c", "d"), s.all().map { it.reminder.id })
    s.exchange(pills, all)
    assertEquals("a list from before the app knew", listOf("c", "d"), s.all().map { it.reminder.id })
    assertEquals(setOf(pills), s.apps.value)
    s.exchange(pills, list())
    assertTrue(s.apps.value.isEmpty())
  }

  @Test fun itLooksLikeTheAppItIsAbout_whenThatIsHere() = runBlocking {
    val pm = shadowOf(context.packageManager)
    val s = store()
    s.exchange(pills, list(meeting.copy(looksLike = "com.cocoparrot.birthday")))
    val a = alarms(s)
    val key = s.all().single().key
    pm.getInternalMutablePackageInfo(pills).applicationInfo!!.nonLocalizedLabel = "Coco Pills"
    assertEquals("Coco Pills", a.content(key)!!.rungFor!!.name)
    pm.installPackage(PackageInfo().apply { packageName = "com.cocoparrot.birthday"; applicationInfo = ApplicationInfo().apply { packageName = "com.cocoparrot.birthday"; nonLocalizedLabel = "Coco Birthday" } })
    assertEquals("Coco Birthday", a.content(key)!!.rungFor!!.name)
  }
}
