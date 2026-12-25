package app.coco.birthday.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import app.coco.birthday.BirthdayBrand
import app.coco.birthday.MainNavigation
import app.coco.birthday.data.ANNIVERSARY
import app.coco.birthday.data.AppData
import app.coco.birthday.data.BIRTHDAY
import app.coco.birthday.data.BirthdayApi
import app.coco.birthday.data.Birthdays
import app.coco.birthday.data.EventDto
import app.coco.birthday.data.PeopleResponse
import app.coco.birthday.data.PersonDto
import app.coco.birthday.data.SettingsDto
import app.coco.birthday.data.Token
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.PhoneAppState
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.StoredSession
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.network.CocoJson
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.breakable
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val LONG = "Maximiliane Alexandra von Hohenstein-Wittgenstein zu Schwarzenberg"

/** The screens on a simulated Android, with large text (1.3×) and made-up people from a server in memory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class ScreensTest {
  @get:Rule val rule = createComposeRule()

  private fun event(kind: String, days: Int, turning: Int) = EventDto(kind, month = 7, day = 14, year = 1990, next = "2027-07-14", nextDate = "2027-07-14", daysAway = days, turning = turning)
  private val people = CopyOnWriteArrayList(
    listOf(
      PersonDto("p1", "Mia Thompson", events = listOf(event(BIRTHDAY, 0, 34), event(ANNIVERSARY, 160, 10)), notes = "Likes maps"),
      PersonDto("p2", LONG, starred = true, events = listOf(event(BIRTHDAY, 5, 65))),
      PersonDto("p3", "Ravi Singh", events = listOf(event(BIRTHDAY, 90, 42))),
    ),
  )
  private var refuse = false
  private var calendar = PhoneAppState.READY
  private var settings = SettingsDto("Europe/Berlin", listOf(8, 18), 3)
  private val json = headersOf(HttpHeaders.ContentType, "application/json")
  private val engine = MockEngine { req ->
    val body = String(req.body.toByteArray())
    val id = req.url.segments.last()
    when {
      refuse && req.method != HttpMethod.Get -> respond("""{"error":"The server is having a day off"}""", HttpStatusCode.InternalServerError, json)
      id == "settings" -> {
        if (req.method == HttpMethod.Put) settings = CocoJson.decodeFromString(body)
        respond(CocoJson.encodeToString(SettingsDto.serializer(), settings), headers = json)
      }
      req.method == HttpMethod.Get -> respond(CocoJson.encodeToString(PeopleResponse.serializer(), PeopleResponse("2026-12-23", people)), headers = json)
      req.method == HttpMethod.Delete -> {
        people.removeAll { it.id == id }
        respond("{}", headers = json)
      }
      else -> {
        val sent = CocoJson.decodeFromString<PersonDto>(body)
        val saved = if (req.method == HttpMethod.Post) sent.copy(id = "new") else sent.copy(id = id)
        people.removeAll { it.id == saved.id }
        people += saved
        respond(CocoJson.encodeToString(PersonDto.serializer(), saved), headers = json)
      }
    }
  }
  private val api = BirthdayApi({ "https://b.test" }, Token(), engine)
  private val data = AppData(Birthdays(MemoryKeyValueStore()) { api }, api, CoroutineScope(SupervisorJob() + Dispatchers.IO), { "https://b.test" }) { calendar }
  private val restoring = StateRestorationTester(rule)

  private fun open(content: @androidx.compose.runtime.Composable () -> Unit = { MainNavigation() }) = restoring.setContent {
    CocoTheme(BirthdayBrand) {
      CompositionLocalProvider(
        LocalData provides data, LocalMessages provides rememberMessages(),
        LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f), content = content,
      )
    }
  }

  private fun there(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

  private fun waitFor(text: String) = try {
    rule.waitUntil(5_000) { there(text) }
  } catch (e: ComposeTimeoutException) {
    val shown = rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
    throw AssertionError("“$text” isn't there. On the screen: $shown", e)
  }

  private fun gone(text: String) = rule.waitUntil(5_000) { !there(text) }
  private fun click(text: String) = rule.onNodeWithText(text).performClick()

  @Test fun theList_saysEverythingAboutEveryone() {
    open()
    waitFor("Mia Thompson")
    listOf("Today", "Next 7 days", "Later").forEach { assertTrue(it, there(it)) }
    rule.onNodeWithText(LONG.breakable()).assertIsDisplayed()
    rule.onNodeWithText("Anniversary\u00A0· 10\u00A0years", substring = true).assertIsDisplayed()
    rule.onNode(hasSetTextAction()).performTextInput("ravi")
    gone("Mia Thompson")
    assertTrue(there("Ravi Singh"))
  }

  @Test fun someoneWithTwoDates_hasTwoRows_selectedTogether() {
    open()
    waitFor("Mia Thompson")
    assertEquals(2, rule.onAllNodes(hasText("Mia Thompson")).fetchSemanticsNodes().size)
    rule.onAllNodes(hasText("Mia Thompson")).onLast().performTouchInput { longClick() }
    waitFor("1 selected")
    assertEquals(2, rule.onAllNodes(hasContentDescription("Selected")).fetchSemanticsNodes().size)
  }

  @Test fun selecting_putsTheActionsAtTheBottom_andDeletingAsksFirst() {
    open()
    waitFor("Ravi Singh")
    rule.onAllNodes(hasText("Mia Thompson")).onFirst().performTouchInput { longClick() }
    click("Ravi Singh")
    waitFor("2 selected")
    assertTrue(!there("Settings"))
    click("Delete")
    waitFor("Delete 2 people?")
    assertEquals(3, people.size)
    rule.onAllNodes(hasText("Delete")).onLast().performClick()
    gone("Ravi Singh")
    assertEquals(listOf("p2"), people.map { it.id })
    waitFor("Settings")
  }

  @Test fun aStar_isPutBack_whenTheServerRefuses() {
    open()
    waitFor("Mia Thompson")
    rule.onAllNodes(hasContentDescription("Star")).onFirst().performClick()
    rule.waitUntil(5_000) { people.first { it.id == "p1" }.starred }
    refuse = true
    rule.onAllNodes(hasContentDescription("Unstar")).onFirst().performClick()
    waitFor("Not saved. The server is having a day off")
    assertTrue(data.birthdays.people.value!!.first { it.id == "p1" }.starred)
  }

  @Test fun aPersonsPage() {
    open()
    waitFor("Mia Thompson")
    rule.onAllNodes(hasText("Mia Thompson")).onFirst().performClick()
    waitFor("Likes maps")
    listOf("Turns\u00A034", "Born 14\u00A0July\u00A01990", "On the day, at 08:00 and 18:00.").forEach(::waitFor)
    click("Edit")
    waitFor("Edit person")
    click("Save")
    gone("Edit person")
    assertEquals("Likes maps", people.first { it.id == "p1" }.notes)
    click("Delete")
    waitFor("Delete Mia Thompson?")
    rule.onAllNodes(hasText("Delete")).onLast().performClick()
    waitFor("Upcoming")
    gone("Mia Thompson")
  }

  /** The dialog that plans and changes one isn't opened here: a text field in a dialog never comes to rest on the simulated Android. */
  @Test fun aPlannedPresent_isInTheList_andKeptWhenTheFormIsSaved() {
    fun planned() = people.first { it.id == "p1" }.presents
    people[0] = people[0].copy(presents = listOf("A blue scarf"))
    open()
    waitFor("Present: A blue scarf")
    assertEquals(2, rule.onAllNodes(hasText("Present: A blue scarf", substring = true)).fetchSemanticsNodes().size)
    rule.onAllNodes(hasText("Mia Thompson")).onFirst().performClick()
    waitFor("Planned presents")
    rule.onNodeWithText("A blue scarf").performScrollTo().assertIsDisplayed()
    click("Edit")
    waitFor("Edit person")
    click("Save")
    gone("Edit person")
    assertEquals(listOf("A blue scarf"), planned())
  }

  @Test fun theForm_saysWhatIsMissing_andKeepsWhatIsTyped() {
    open { EditPersonScreen(null, startStarred = true, onBack = {}) }
    click("Other")
    click("Save")
    listOf("Give the person a name.", "Say what this date is.", "Choose a date.").forEach(::waitFor)
    rule.onNodeWithText("Give the person a name.").assertIsDisplayed()
    rule.onNode(hasSetTextAction() and hasText("Name")).performTextInput("Lena\nMaria")
    gone("Give the person a name.")
    restoring.emulateSavedInstanceStateRestore()
    rule.onNodeWithText("Lena Maria").assertIsDisplayed()
    click("Birthday")
    rule.onNodeWithText("Pick a date").performScrollTo().performClick()
    click("15")
    click("OK")
    click("Save")
    rule.waitUntil(5_000) { people.any { it.id == "new" } }
    val saved = people.first { it.id == "new" }
    assertEquals("Lena Maria" to true, saved.name to saved.starred)
    assertEquals(BIRTHDAY to 15, saved.events.single().let { it.kind to it.day })
  }

  @Test fun theAccount_isOneRowInSettings_andEverythingElseOnItsOwnPage() {
    signedIn(LONG)
    open()
    waitFor("Upcoming")
    click("Settings")
    val row = "Signed in as ${LONG.breakable()}"
    waitFor(row)
    waitFor("08:00")
    listOf("Change password", "Sign out", "Signed-in devices", "Server:", "Two-step").forEach { assertTrue(it, !there(it)) }
    // It may have been scrolled to where the tabs float over it.
    rule.onNodeWithText(row).performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
    waitFor("Signed-in devices")
    listOf("Coco account", "$row (owner)", "Two-step verification is on.", "Server: https://auth.test", "Change password", "Pixel 9 (this device)", "Old tablet").forEach(::waitFor)
    rule.onNodeWithContentDescription("Back").performClick()
    waitFor("Reminders")
    // Still on the Settings tab, scrolled to where it was.
    rule.onNodeWithText(row).assertIsDisplayed()
    gone("Change password")
  }

  /** The app's account, signed in as [name] on two devices, against an auth server in memory. */
  private fun signedIn(name: String) {
    val cipher = object : TokenCipher {
      override fun encrypt(plain: ByteArray) = plain
      override fun decrypt(sealed: ByteArray) = sealed
    }
    val store = SecureTokenStore(MemoryKeyValueStore(), cipher, ServerUrls("https://auth.test", "https://b.test"))
    store.session = StoredSession("a", "r", Long.MAX_VALUE, "s1", AuthUser(id = 1, username = name, kind = "owner", apps = listOf("birthday"), mfa = true))
    val server = MockEngine {
      respond("""{"sessions":[{"id":"s1","clientName":"Pixel 9","current":true},{"id":"s2","clientName":"Old tablet"}]}""", headers = json)
    }
    // The app makes these in Application.onCreate, which this test leaves out.
    CocoAuth::class.java.getDeclaredField("instance").apply { isAccessible = true }
      .set(CocoAuth, CocoAccount(store, "birthday", "Test phone", engine = server))
  }

  @Test fun withoutCalendar_theListSaysThatNobodyIsRemindedOf() {
    calendar = PhoneAppState.MISSING
    open()
    waitFor("You won't be reminded on this phone")
    waitFor("Install it and sign in")
    assertTrue(there("Mia Thompson"))
  }

  @Test fun withCalendar_nothingIsSaid() {
    open()
    waitFor("Mia Thompson")
    assertTrue(!there("You won't be reminded"))
  }

  @Test fun reminderHours_areSavedAtOnce_andTheLastOneStays() {
    open { androidx.compose.foundation.layout.Column { ReminderSettings() } }
    waitFor("08:00")
    click("09:00")
    rule.waitUntil(5_000) { settings.notifyHours == listOf(8, 9, 18) }
    listOf("08:00", "09:00", "18:00").forEach(::click)
    rule.waitUntil(5_000) { settings.notifyHours == listOf(18) }
    refuse = true
    click("20:00")
    waitFor("Not saved. The server is having a day off")
  }
}
