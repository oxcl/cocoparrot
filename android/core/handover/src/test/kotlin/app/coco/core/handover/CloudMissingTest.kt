package app.coco.core.handover

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudMissingTest {
  private val context: Application = ApplicationProvider.getApplicationContext()
  private val shown = context.getSystemService(NotificationManager::class.java)
  private var now = 1_800_000_000_000L
  private var list = emptyList<AppReminder>()

  private fun publish(): List<String?> = runBlocking {
    CloudReminders.publish()
    shadowOf(shown).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) }
  }

  @Test fun withoutCocoCloud_itIsSaidOnceADay_whileThereIsSomethingToRing() {
    shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    CloudReminders.install(context, object : ReminderSource {
      override suspend fun reminders(now: Long) = list
      override suspend fun onAnswers(answers: List<AppAnswer>) = Unit
    }) { now }
    assertEquals("nothing to ring", emptyList<String>(), publish())
    assertEquals(CloudAppState.MISSING, CloudReminders.state.value)

    list = listOf(AppReminder("a", "Pill", "", "#336699", heading = "", rule = AlarmRule(AlarmStyle.ALARM), times = listOf(AppTime(now + 1000, now + 2000))))
    assertEquals(listOf("Reminders won't ring"), publish())
    shown.cancelAll()
    now += 3_600_000
    assertEquals("not again after an hour", emptyList<String>(), publish())
    now += 86_400_000
    assertEquals(listOf("Reminders won't ring"), publish())

    CloudMissing.over(context)
    assertEquals(0, shadowOf(shown).allNotifications.size)
    assertEquals("said at once when it goes missing again", 1, publish().size)
  }
}
