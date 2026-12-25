package app.coco.core.alarm

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Vibrator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.coco.core.store.AndroidSqlDb
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager

/** How long a screen may take to get there: long, so a busy computer does not fail the test. */
private const val PATIENCE = 30_000L

/** The engine on a simulated Android: the phone's own SQLite, notifications, the exact alarm, receivers and the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CocoAlarmsTest {
  // The screens hear from the alarm engine on the main thread, as on a phone. With the rule's own dispatcher a background
  // thread changes them while they are being drawn, and now and then a change is lost.
  @get:Rule val rule = createComposeRule(StandardTestDispatcher())

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val nm = context.getSystemService(NotificationManager::class.java)
  private val min = 60_000L
  private val start = System.currentTimeMillis()
  private var now = start

  private var due = emptyList<DueAlarm>()
  private var next: Long? = null
  private var broken: String? = null
  private var feedFails = false
  /** What is still there although it has run out. */
  private var overdue = emptyList<DueAlarm>()
  private var extrasAt: Long? = null
  private val told = ArrayList<Long?>()
  private val answered = ArrayList<Pair<String, String>>()

  private val source = object : AlarmSource {
    override suspend fun feed(now: Long) = if (feedFails) error("no feed") else AlarmFeed(due, next)
    override suspend fun find(key: String, now: Long) = overdue.firstOrNull { it.key == key }
    override suspend fun content(key: String) =
      if (key == broken) error("cannot be shown")
      else AlarmContent("Title $key", "Text $key", 0xFFAA0000.toInt(), Intent(Intent.ACTION_VIEW), listOf(AlarmAction("done", "Done"), AlarmAction.Dismiss), at = start, emoji = "🎂")

    override suspend fun onAction(key: String, actionId: String) {
      answered.add(key to actionId)
      due = due.filter { it.key != key }
    }

    override suspend fun extras(now: Long) = extrasAt
  }

  private val states by lazy { SqlAlarmStates(AndroidSqlDb(context, "alarms.db", 1, listOf(SqlAlarmStates.TABLE))) }

  @Before fun install() {
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    CocoAlarms.install(
      context,
      AlarmApp(
        source, { states }, CocoBrand("Test", Icons.Outlined.Notifications, Accents.Blue), android.R.drawable.ic_dialog_info, "Time for this", "Loud", "Quiet", onNext = { told.add(it) }, clock = { now },
      ),
    )
  }

  private fun thing(key: String, style: AlarmStyle = AlarmStyle.ALARM) = DueAlarm(key, start, start + 120 * min, AlarmRule(style))

  private fun refresh() = runBlocking { CocoAlarms.refresh() }
  private fun posted(key: String): Notification? = shadowOf(nm).getNotification("alarm:$key", 1)
  private fun titles(n: Notification) = n.actions.map { it.title.toString() }
  private fun alarm() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.singleOrNull()

  private fun waitFor(what: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000L
    while (!what()) {
      if (System.nanoTime() > end) throw AssertionError("Timed out")
      shadowOf(android.os.Looper.getMainLooper()).idle()
      Thread.sleep(10)
    }
  }

  @Test fun theAppMakesTheNoiseNotTheChannel() {
    val c = nm.getNotificationChannel(CocoAlarms.CHANNEL_ALARM)
    assertNull(c.sound)
    assertFalse(c.shouldVibrate())
    assertEquals("Quiet", nm.getNotificationChannel(CocoAlarms.CHANNEL_REMINDER).name)
  }

  @Test fun aLoudAlarmSoundsUntilItIsAnswered() = runBlocking {
    due = listOf(thing("nag", AlarmStyle.NAG))
    refresh()
    assertFalse(AlarmSound.ringing)
    assertNull(shadowOf(context).nextStartedActivity)
    due = listOf(thing("a"), thing("b"))
    refresh()
    assertTrue(AlarmSound.ringing)
    assertTrue(shadowOf(context.getSystemService(Vibrator::class.java)).isVibrating)
    assertEquals(AlarmRingService::class.java.name, shadowOf(context).nextStartedService.component!!.className)
    // The screen opens by itself, not only through the notification.
    assertEquals(CocoAlarmActivity::class.java.name, shadowOf(context).nextStartedActivity.component!!.className)
    CocoAlarms.answer("a", "done")
    assertTrue(AlarmSound.ringing)
    CocoAlarms.snooze("b")
    assertFalse(AlarmSound.ringing)
    assertFalse(shadowOf(context.getSystemService(Vibrator::class.java)).isVibrating)
    now = start + 10 * min
    refresh()
    assertTrue(AlarmSound.ringing)
    CocoAlarms.dismiss("b")
    assertFalse(AlarmSound.ringing)
  }

  @Test fun theSoundOfAnUnansweredAlarmEndsAndComesBackWithTheNextRing() {
    due = listOf(DueAlarm("a", start, start + 120 * min, AlarmRule(AlarmStyle.ALARM, nagEveryMin = 30)))
    refresh()
    now = start + 11 * min
    refresh()
    assertFalse(AlarmSound.ringing)
    now = start + 30 * min
    refresh()
    assertTrue(AlarmSound.ringing)
  }

  @Test fun theServiceStaysOnlyWhileItRings() {
    val quiet = org.robolectric.Robolectric.buildService(AlarmRingService::class.java).create().startCommand(0, 1)
    assertTrue(shadowOf(quiet.get()).isStoppedBySelf)
    due = listOf(thing("a"))
    refresh()
    val s = org.robolectric.Robolectric.buildService(AlarmRingService::class.java).create().startCommand(0, 1)
    assertFalse(shadowOf(s.get()).isStoppedBySelf)
    assertEquals(CocoAlarms.CHANNEL_RINGING, shadowOf(s.get()).lastForegroundNotification.channelId)
    runBlocking { CocoAlarms.dismiss("a") }
    assertTrue(shadowOf(s.get()).isStoppedBySelf)
  }

  @Test fun aTestAlarmRingsLikeARealOneAndStops() = runBlocking {
    CocoAlarms.tryOut()
    assertFalse(AlarmSound.ringing)
    assertEquals(start + 10_000, alarm()!!.triggerAtMs)
    now = start + 10_000
    // The process may have been gone in between.
    install()
    refresh()
    assertTrue(AlarmSound.ringing)
    assertEquals(listOf("Stop"), titles(posted(CocoAlarms.TEST_KEY)!!))
    CocoAlarms.answer(CocoAlarms.TEST_KEY, "stop")
    assertFalse(AlarmSound.ringing)
    assertNull(posted(CocoAlarms.TEST_KEY))
    assertNull(alarm())
    assertTrue(answered.isEmpty())
  }

  @Test fun aLoudAlarmStaysAndOpensFullScreenTheOthersDoNot() {
    due = listOf(thing("loud"), thing("nag", AlarmStyle.NAG), thing("once", AlarmStyle.NOTIFICATION))
    refresh()
    val loud = posted("loud")!!
    assertEquals(CocoAlarms.CHANNEL_ALARM, loud.channelId)
    assertTrue(loud.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertEquals(CocoAlarmActivity::class.java.name, shadowOf(loud.fullScreenIntent).savedIntent.component!!.className)
    assertEquals("🎂 Title loud", loud.extras.getString(Notification.EXTRA_TITLE))
    assertEquals(listOf("Done", "Snooze 10 min", "Dismiss"), titles(loud))
    for (key in listOf("nag", "once")) {
      val n = posted(key)!!
      assertEquals(CocoAlarms.CHANNEL_REMINDER, n.channelId)
      assertNull(n.fullScreenIntent)
    }
    // Only the loud one is on the full-screen alarm.
    assertEquals(listOf("loud"), CocoAlarms.ringing.value.map { it.due.key })
  }

  @Test fun setsOneClockAlarmForTheNextThingToHappen() {
    next = start + 30 * min
    refresh()
    assertEquals(start + 30 * min, alarm()!!.triggerAtMs)
    assertTrue(alarm()!!.alarmClockInfo != null)
    extrasAt = start + 20 * min
    refresh()
    assertEquals(start + 20 * min, alarm()!!.triggerAtMs)
    next = null
    extrasAt = null
    refresh()
    assertNull(alarm())
  }

  @Test fun tellsTheAppWhenTheNextOneIs() {
    next = start + 30 * min
    refresh()
    next = null
    refresh()
    assertEquals(listOf(start + 30 * min, null), told)
  }

  @Test fun remembersWhetherThePhoneWokeTheAppInTime() {
    next = start + 30 * min
    refresh()
    assertNull(WakeLog.last(context))
    now = start + 30 * min + 500
    next = start + 60 * min
    refresh()
    assertEquals(WakeLog.Wake(start + 30 * min, now), WakeLog.last(context))
    assertFalse(WakeLog.last(context)!!.late)
    // Slept until somebody opened the app.
    now = start + 300 * min
    refresh()
    assertEquals(WakeLog.Wake(start + 60 * min, now), WakeLog.last(context))
    assertTrue(WakeLog.last(context)!!.late)
  }

  @Test fun onlyAXiaomiNeedsItsOwnSwitchesAndThePersonCanSayTheyAreOn() {
    assertTrue(AlarmNeed.missing(context).none { it.xiaomi })
    org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "MANUFACTURER", "Xiaomi")
    assertTrue(AlarmNeed.XIAOMI_BATTERY in AlarmNeed.missing(context, loud = false))
    AlarmNeed.XIAOMI_BATTERY.confirm(context)
    assertFalse(AlarmNeed.XIAOMI_BATTERY in AlarmNeed.missing(context))
  }

  @Test @Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h2000dp") fun theGuideListsWhatIsMissingAndOpensItsSetting() {
    rule.setContent { CocoTheme(CocoAlarms.app.brand) { AlarmSetupScreen(onDone = {}) } }
    val missing = AlarmNeed.missing(context)
    assertTrue(AlarmNeed.BATTERY in missing)
    rule.onNodeWithText(AlarmNeed.BATTERY.text).assertExists()
    rule.onAllNodesWithText("Open the setting")[missing.indexOf(AlarmNeed.BATTERY)].performClick()
    assertEquals(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, shadowOf(context).nextStartedActivity.action)
  }

  @Test fun withoutThePermissionTheAlarmIsInexact() {
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    next = start + 30 * min
    refresh()
    assertEquals(start + 30 * min, alarm()!!.triggerAtMs)
    assertNull(alarm()!!.alarmClockInfo)
  }

  @Test fun whatIsOverIsCleared() {
    due = listOf(thing("a"))
    refresh()
    due = emptyList()
    refresh()
    assertNull(posted("a"))
    assertTrue(states.all().isEmpty())
    assertTrue(CocoAlarms.ringing.value.isEmpty())
  }

  @Test fun snoozeIsSilentThenRingsAgain() = runBlocking {
    due = listOf(thing("a"))
    refresh()
    CocoAlarms.snooze("a")
    assertNull(posted("a"))
    assertTrue(CocoAlarms.ringing.value.isEmpty())
    assertEquals(start + 10 * min, alarm()!!.triggerAtMs)
    now = start + 10 * min
    refresh()
    assertTrue(posted("a") != null)
    assertEquals(listOf(AlarmState("a", 1, now, snoozedUntil = now)), states.all())
    CocoAlarms.snooze("a", minutes = 25)
    assertEquals(now + 25 * min, states.all().single().snoozedUntil)
  }

  @Test fun aSnoozeThatOutlastsTheThingStillRings() = runBlocking {
    val short = DueAlarm("a", start, start + 5 * min, AlarmRule(AlarmStyle.ALARM))
    due = listOf(short)
    refresh()
    CocoAlarms.snooze("a")
    // Its time is over: the app no longer lists it, but it is still there.
    due = emptyList()
    overdue = listOf(short)
    now = start + 5 * min
    refresh()
    assertEquals(start + 10 * min, alarm()!!.triggerAtMs)
    now = start + 10 * min
    refresh()
    assertTrue(posted("a") != null)
    assertEquals(listOf("a"), CocoAlarms.ringing.value.map { it.due.key })
    // And can be snoozed again.
    CocoAlarms.snooze("a")
    now = start + 20 * min
    refresh()
    assertTrue(posted("a") != null)
    // Unanswered, it is over half an hour after the snooze ended.
    now = start + 50 * min
    refresh()
    assertNull(posted("a"))
    assertTrue(states.all().isEmpty())
  }

  @Test fun aSnoozedThingThatIsGoneOrAnsweredDoesNotRing() = runBlocking {
    val short = DueAlarm("a", start, start + 5 * min, AlarmRule(AlarmStyle.ALARM))
    due = listOf(short)
    refresh()
    CocoAlarms.snooze("a")
    due = emptyList()
    now = start + 10 * min
    refresh()
    assertNull(posted("a"))
    assertTrue(states.all().isEmpty())
    assertNull(alarm())
  }

  @Test fun aDismissedThingStaysSilentButAnotherOneRings() = runBlocking {
    due = listOf(thing("a"), thing("b"))
    refresh()
    CocoAlarms.dismiss("a")
    now = start + 60 * min
    refresh()
    assertNull(posted("a"))
    assertTrue(posted("b") != null)
    assertEquals(listOf("b"), CocoAlarms.ringing.value.map { it.due.key })
    // What isn't due leaves nothing behind.
    CocoAlarms.dismiss("nothing")
    assertEquals(setOf("a", "b"), states.all().map { it.key }.toSet())
  }

  @Test fun aSwipedAwaySingleNotificationStaysGone() {
    due = listOf(thing("a", AlarmStyle.NOTIFICATION))
    refresh()
    nm.cancelAll()
    now = start + 60 * min
    refresh()
    assertNull(posted("a"))
  }

  @Test fun oneThatCannotBeShownStopsNeitherTheOthersNorTheNextAlarm() {
    broken = "a"
    due = listOf(thing("a"), thing("b"))
    refresh()
    assertTrue(posted("b") != null)
    assertEquals(listOf("b"), CocoAlarms.ringing.value.map { it.due.key })
    assertEquals(start + 10 * min, alarm()!!.triggerAtMs)
  }

  @Test fun anAppThatCannotSayWhatIsDueIsAskedAgainSoon() {
    feedFails = true
    refresh()
    assertEquals(start + 5 * min, alarm()!!.triggerAtMs)
  }

  @Test fun theButtonsOfTheNotificationReachTheAppAndTheEngine() {
    // Keys may hold anything.
    val a = "cal:1#2 ü/3"
    due = listOf(thing(a), thing("b"), thing("c"))
    refresh()
    posted(a)!!.actions[0].actionIntent.send()
    waitFor { posted(a) == null && states.all().none { it.key == a } }
    assertEquals(listOf(a to "done"), answered)
    posted("b")!!.actions[1].actionIntent.send()
    waitFor { states.all().any { it.key == "b" && it.snoozedUntil == start + 10 * min } }
    posted("c")!!.actions[2].actionIntent.send()
    waitFor { states.all().any { it.key == "c" && it.dismissed } }
    waitFor { posted("b") == null && posted("c") == null && CocoAlarms.ringing.value.isEmpty() }
    assertEquals(1, answered.size)
  }

  @Test fun aRestartSetsTheAlarmAgainAndKeepsASnooze() = runBlocking {
    due = listOf(thing("a"))
    refresh()
    CocoAlarms.snooze("a")
    val am = context.getSystemService(AlarmManager::class.java)
    for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
      // The phone forgot everything.
      shadowOf(am).scheduledAlarms.toList().forEach { am.cancel(it.operation!!) }
      nm.cancelAll()
      assertNull(alarm())
      context.sendBroadcast(Intent(action).setPackage(context.packageName))
      waitFor { alarm() != null }
      assertEquals(start + 10 * min, alarm()!!.triggerAtMs)
      assertNull(posted("a"))
    }
  }

  // A phone's screen: the list composes only the cards that fit.
  @Test @Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp") fun theFullScreenAlarmShowsWhatRingsAndClosesWithTheLastAnswer() {
    due = listOf(thing("a"), thing("b"), thing("quiet", AlarmStyle.NAG))
    var done = false
    rule.setContent { CocoTheme(CocoAlarms.app.brand) { CocoAlarmScreen(onDone = { done = true }) } }
    // The screen itself looks at what is due: the process may have just started.
    rule.waitUntil(PATIENCE) { rule.onAllNodesWithText("Title b").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Time for this").assertExists()
    rule.onNodeWithText("Title quiet").assertDoesNotExist()
    runBlocking { CocoAlarms.answer("a", "done") }
    rule.waitUntil(PATIENCE) { rule.onAllNodesWithText("Title a").fetchSemanticsNodes().isEmpty() }
    assertFalse(done)
    rule.onNodeWithText("Snooze 10 min").assertIsDisplayed().performClick()
    rule.waitUntil(PATIENCE) { done }
    assertEquals(start + 10 * min, states.all().single { it.key == "b" }.snoozedUntil)
  }

  @Test fun theAlarmActivityStartsAndClosesWhenNothingRings() {
    val c = org.robolectric.Robolectric.buildActivity(CocoAlarmActivity::class.java).setup()
    rule.waitUntil(PATIENCE) { c.get().isFinishing }
  }
}
