package app.coco.calendar.alarm

import android.app.Application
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
import app.coco.core.alarm.AlarmFeed
import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmSource
import app.coco.core.alarm.AlarmStyle
import app.coco.core.alarm.DueAlarm
import app.coco.core.alarm.RungFor
import app.coco.core.handover.AppAnswer
import app.coco.core.handover.AppButton
import app.coco.core.handover.AppReminder
import app.coco.core.handover.AppTime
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

  private val event = DueAlarm("uid|1|10|nag", now, now + hour, AlarmRule(AlarmStyle.NAG))
  private val events = object : AlarmSource {
    override suspend fun feed(now: Long) = AlarmFeed(listOf(event), start + 50 * hour)
    override suspend fun find(key: String, now: Long) = event.takeIf { it.key == key }
    override suspend fun content(key: String) = null
    override suspend fun onAction(key: String, actionId: String) = Unit
  }

  private fun store() = AppReminders(context) { now }
  private fun alarms(store: AppReminders) = AllAlarms(context, events, store, CoroutineScope(Dispatchers.Unconfined))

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

  @Test fun itRingsWithTheEvents_andSurvivesARestart() = runBlocking {
    store().exchange(pills, list(dose()))
    val a = alarms(store())
    val feed = a.feed(now)
    val key = "app|$pills|pill:1|$start"
    assertEquals(listOf(event.key, key), feed.due.map { it.key })
    assertEquals(start + 6 * hour, feed.nextDueAt)
    val c = a.content(key)!!
    assertEquals(listOf("Ibuprofen", "Take 1 tablet", "Time for your pills"), listOf(c.title, c.text, c.heading))
    assertEquals(listOf("take", "skip"), c.actions.map { it.id })
    assertEquals(pills, c.open.component!!.packageName)
    // Over, but still there for a snooze that ends later.
    now += 3 * hour
    assertEquals(listOf(event.key), a.feed(now).due.map { it.key })
    assertEquals(start, a.find(key, now)!!.dueAt)
    assertEquals(event, a.find(event.key, now))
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
    // An app that names no icon: Calendar's in the status bar, but still its own name and picture.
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

  @Test fun loudOnesAreKnown() {
    val s = store()
    assertTrue(!s.anyLoud())
    s.exchange(pills, list(dose()))
    assertTrue(s.anyLoud())
  }
}
