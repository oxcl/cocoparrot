package app.coco.mail

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.coco.core.calendar.Calendar
import app.coco.core.network.CocoJson
import app.coco.core.ui.CocoTheme
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The invitation card on a simulated Android: a small phone with large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
class InviteCardTest {
  @get:Rule val rule = createComposeRule()

  private var invite by mutableStateOf(CocoJson.decodeFromString(FullMessage.serializer(), INVITE_MESSAGE).invite!!)
  private var busy by mutableStateOf(false)
  private val calls = mutableListOf<String>()

  private fun show(scopes: List<String> = listOf("read", "send", "organize"), height: Int = 320) = rule.setContent {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
      CocoTheme(MailBrand) {
        Box(Modifier.requiredSize(320.dp, height.dp)) {
          InviteCard(invite, scopes, Calendar.Gregorian, busy, { calls += it }, { calls += "import" }, { calls += "open $it" }, zone = ZoneId.of("Europe/Berlin"))
        }
      }
    }
  }

  @Test fun everythingIsThere_andTheAnswersStayInSight() {
    show()
    for (text in listOf("Yes", "Maybe", "No")) rule.onNodeWithText(text).assertIsDisplayed().assertIsNotSelected()
    for (text in listOf("Invitation", "Team dinner", "Thu, Dec 24, 2026 · 3 Dey 1405", "Every week on Thu", "Place: Café Zeit, Berlin", "Organizer: The Boss <boss@corp.test>", "One date was unreadable")) {
      rule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }
    rule.onNodeWithText("2 guests, 1 going").performScrollTo().performClick()
    rule.onNodeWithText("Me <me@gmail.com> (you): no answer yet").performScrollTo().assertIsDisplayed()
    rule.onNodeWithText("Yes").assertIsDisplayed()
  }

  @Test fun theMailGetsAllTheCardDoesNotNeed() {
    invite = Invite(events = listOf(InviteEvent(title = "Short")))
    rule.setContent {
      CocoTheme(MailBrand) {
        Column(Modifier.requiredSize(320.dp, 600.dp)) {
          InviteCard(invite, emptyList(), Calendar.Gregorian, false, {}, {}, {}, Modifier.atMostHalfHeight().testTag("card"))
          Box(Modifier.weight(1f).fillMaxWidth().testTag("mail"))
        }
      }
    }
    fun height(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top }
    assert(height("card") < 250.dp)
    assertEquals(600f, (height("card") + height("mail")).value, 1f)
    invite = invite.copy(notes = List(40) { "note $it" })
    rule.waitForIdle()
    assertEquals(300f, height("mail").value, 1f)
  }

  @Test fun anAnswerIsChosen_andWaitsWhileItIsSent() {
    show()
    rule.onNodeWithText("Maybe").performClick()
    assertEquals(listOf("tentative"), calls)
    invite = invite.answered("tentative")
    busy = true
    rule.onNodeWithText("Maybe").assertIsSelected().assertIsNotEnabled()
    rule.onNodeWithText("Yes").assertIsNotSelected()
  }

  @Test fun anEventInTheCalendarCanBeOpened() {
    invite = invite.copy(canRespond = false, events = invite.events.map { it.copy(eventId = "e1", calendar = InviteCalendar("Private")) })
    installCalendar()
    show()
    rule.onNodeWithText("In your calendar “Private”").performScrollTo().assertIsDisplayed()
    rule.onNodeWithText("Add to calendar").assertDoesNotExist()
    rule.onNodeWithText("Open in Calendar").performClick()
    assertEquals(listOf("open e1"), calls)
  }

  @Test fun aFileIsImported_onlyWithThePermission() {
    invite = invite.copy(method = "PUBLISH", canRespond = false)
    show()
    rule.onNodeWithText("Event").assertIsDisplayed()
    rule.onNodeWithText("Add to calendar").performClick()
    assertEquals(listOf("import"), calls)
  }

  @Test fun withoutPermissionThereAreNoButtons() {
    show(scopes = listOf("read"))
    for (text in listOf("Yes", "Add to calendar", "Open in Calendar")) rule.onNodeWithText(text).assertDoesNotExist()
    rule.onNodeWithText("Team dinner").assertIsDisplayed()
  }

  private val context = ApplicationProvider.getApplicationContext<Application>()

  private fun installCalendar() = shadowOf(context.packageManager).run {
    val activity = ComponentName("com.cocoparrot.calendar", "app.coco.calendar.MainActivity")
    addActivityIfNotPresent(activity)
    addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("cococalendar") })
  }

  @Test fun opensTheAppWhenItIsInstalled_elseTheWebsiteIfTheBuildHasOne() {
    openInCalendar(context, "e 1/x")
    assertEquals(BuildConfig.CALENDAR_URL.ifEmpty { null }, shadowOf(context).nextStartedActivity?.dataString)
    installCalendar()
    openInCalendar(context, "e 1/x")
    val started = shadowOf(context).nextStartedActivity
    assertEquals("cococalendar://event/e%201%2Fx", started.dataString)
    assertEquals("com.cocoparrot.calendar", started.`package`)
  }

  @Test fun withNowhereToOpenItThereIsNoButton() {
    invite = invite.copy(canRespond = false, events = invite.events.map { it.copy(eventId = "e1", calendar = InviteCalendar("Private")) })
    show()
    if (BuildConfig.CALENDAR_URL.isEmpty()) rule.onNodeWithText("Open in Calendar").assertDoesNotExist() else rule.onNodeWithText("Open in Calendar").assertExists()
  }
}
