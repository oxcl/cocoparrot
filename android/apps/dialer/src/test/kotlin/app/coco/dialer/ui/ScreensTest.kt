package app.coco.dialer.ui

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.telecom.CallAudioState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.breakable
import app.coco.dialer.DialerBrand
import app.coco.dialer.MainNavigation
import app.coco.dialer.Wanted
import app.coco.dialer.call.CallControl
import app.coco.dialer.call.CallScreen
import app.coco.dialer.call.OneCall
import app.coco.dialer.call.Phase
import app.coco.dialer.call.Sim
import app.coco.dialer.call.Sound
import app.coco.dialer.data.CallKind
import app.coco.dialer.data.ContactSync
import app.coco.dialer.data.DialerData
import app.coco.dialer.data.Entry
import app.coco.dialer.data.FakePhone
import app.coco.dialer.data.FakeServer
import app.coco.dialer.data.FakeStore
import app.coco.dialer.data.LoggedCall
import app.coco.dialer.data.PeopleIndex
import app.coco.dialer.data.card
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val LONG = "Maximiliane Alexandra von Hohenstein-Wittgenstein zu Schwarzenberg"

/** The screens on a simulated Android, with large text (1.3×) and a phone in memory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class ScreensTest {
  @get:Rule val rule = createComposeRule()

  private val now = System.currentTimeMillis()
  private val phone = FakePhone().apply {
    add(card("Anna Bakery", "+374 77 123456"))
    add(card(LONG, "5551234567").copy(starred = true, company = "Schwarzenberg"))
    log = listOf(
      LoggedCall(1, "077123456", CallKind.Missed, now, 0), LoggedCall(2, "077123456", CallKind.Missed, now - 1_000, 0),
      LoggedCall(3, "010999888", CallKind.Outgoing, now - 2_000, 75), LoggedCall(4, "", CallKind.Incoming, now - 40L * 86_400_000, 5),
    )
  }
  private val server = FakeServer()
  private val signedIn = MutableStateFlow(false)
  private val ended = MutableStateFlow<String?>(null)
  private val data = DialerData(
    phone, CoroutineScope(SupervisorJob() + Dispatchers.IO), ContactSync(phone, server, FakeStore()),
    { "me".takeIf { signedIn.value } }, signedIn, ended, { "https://d.test" },
  )
  private val called = CopyOnWriteArrayList<String>()

  private fun show(content: @Composable () -> Unit) = rule.setContent {
    CocoTheme(DialerBrand) {
      CompositionLocalProvider(
        LocalData provides data, LocalMessages provides rememberMessages(), LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f), content = content,
      )
    }
  }

  private fun open(wanted: Wanted? = null, mayCall: Boolean = true) {
    if (mayCall) shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
    data.readPeople()
    data.readCalls()
    show { MainNavigation(wanted, call = { called += it }) }
  }

  private fun signedOutAccount() {
    // The app makes this in Application.onCreate, which this test leaves out.
    val cipher = object : TokenCipher {
      override fun encrypt(plain: ByteArray) = plain
      override fun decrypt(sealed: ByteArray) = sealed
    }
    val store = SecureTokenStore(MemoryKeyValueStore(), cipher).apply { servers = ServerUrls("https://auth.test", "https://d.test") }
    CocoAuth::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(CocoAuth, CocoAccount(store, "dialer", "Test phone", engine = MockEngine { respond("{}") }))
  }

  private fun there(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
  private fun waitFor(text: String) = rule.waitUntil("“$text” is there", 5_000) { there(text) }
  private fun gone(text: String) = rule.waitUntil("“$text” is gone", 5_000) { !there(text) }
  private fun click(text: String) = rule.onNodeWithText(text).performClick()
  private fun press(description: String) = rule.onNodeWithContentDescription(description).performClick()

  @Test fun theLastCalls_areAboveTheKeypad_andATapCallsBack() {
    open()
    waitFor("Anna Bakery (2)")
    listOf("Today", "Missed", "Outgoing, 1 min").forEach { assertTrue(it, there(it)) }
    listOf("1", "Star", "0", "Hash").forEach { rule.onNodeWithContentDescription(it).assertIsDisplayed() }
    rule.onNodeWithText("Call").assertIsDisplayed().assertIsNotEnabled()
    click("Anna Bakery (2)")
    assertEquals(listOf("077123456"), called)
  }

  @Test fun typing_findsPeople_andCallsTheNumber() {
    open()
    listOf("2", "6", "6", "2").forEach { press(it) }
    waitFor("Anna Bakery")
    assertTrue(!there("Missed"))
    click("Anna Bakery")
    assertEquals(listOf("+374 77 123456"), called)
    // The keypad is empty again.
    waitFor("Missed")
    listOf("1", "1", "2").forEach { press(it) }
    press("Delete the last digit")
    click("Call")
    assertEquals("11", called.last())
  }

  @Test fun holdingZero_isAPlus() {
    open()
    rule.onNodeWithContentDescription("0").performTouchInput { longClick() }
    press("3")
    rule.onNodeWithText("Call").assertIsEnabled().performClick()
    assertEquals(listOf("+3"), called)
  }

  @Test fun aNumberFromAnotherApp_isOnlyTypedIn() {
    open(Wanted.Number("*100#"))
    waitFor("*100#")
    assertTrue(called.isEmpty())
  }

  @Test fun aNumber_becomesAContact() {
    open(Wanted.Number("098111222"))
    waitFor("New contact")
    click("New contact")
    waitFor("Company")
    assertTrue(there("098111222"))
    rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Boris")
    click("Save")
    waitFor("Mobile")
    assertEquals(card("Boris", "098111222"), phone.contacts.values.last())
  }

  @Test fun aNumber_isAddedToSomeoneWhoIsThere() {
    open(Wanted.Number("098111222"))
    waitFor("Add to contact")
    click("Add to contact")
    waitFor("Anna Bakery")
    click("Anna Bakery")
    waitFor("Edit contact")
    click("Save")
    rule.waitUntil(5_000) { phone.contacts.values.any { it.name == "Anna Bakery" && it.phones.size == 2 } }
  }

  @Test fun theContacts_areFoundOpenedStarredAndDeleted() {
    open(Wanted.Contacts)
    waitFor("Starred")
    rule.onNodeWithText(LONG.breakable()).assertIsDisplayed()
    // No account is nothing to fix.
    listOf("Sign in", "Only on this phone").forEach { assertTrue(it, !there(it)) }
    rule.onNode(hasSetTextAction()).performTextInput("bak")
    gone("Hohenstein")
    click("Anna Bakery")
    waitFor("+374 77 123456")
    press("Call +374 77 123456")
    assertEquals(listOf("+374 77 123456"), called)
    click("Delete")
    waitFor("Delete Anna Bakery?")
    assertEquals(2, phone.contacts.size)
    rule.onAllNodes(hasText("Delete")).onLast().performClick()
    rule.waitUntil(5_000) { phone.contacts.size == 1 }
  }

  @Test fun selecting_putsTheActionsAtTheBottom() {
    open()
    waitFor("010999888")
    rule.onNodeWithText("010999888").performTouchInput { longClick() }
    waitFor("1 selected")
    assertTrue(!there("Contacts"))
    click("Delete")
    gone("010999888")
    assertEquals(3, phone.log.size)
  }

  @Test fun manyGoneContacts_areAskedAbout() {
    signedIn.value = true
    repeat(20) { phone.add(card("P$it", "555000$it")) }
    kotlinx.coroutines.runBlocking { data.syncContacts() }
    phone.contacts.clear()
    kotlinx.coroutines.runBlocking { data.syncContacts() }
    open(Wanted.Contacts)
    waitFor("22 contacts are gone from this phone")
    click("Put them back")
    rule.waitUntil(5_000) { phone.contacts.size == 22 }
    gone("are gone from this phone")
  }

  @Test fun anEndedSession_saysSoOnce_andKeepsWhatWasSynced() = kotlinx.coroutines.runBlocking {
    signedIn.value = true
    data.syncContacts()
    signedIn.value = false
    ended.value = "This device was signed out."
    data.clearStatus()
    open(Wanted.Contacts)
    waitFor("Sync has stopped")
    waitFor("Turn on again")
    // Deleted while nobody was signed in: it doesn't come back.
    phone.contacts.entries.removeAll { it.value.name == "Anna Bakery" }
    data.syncContacts()
    assertEquals(2, server.alive.size)
    signedIn.value = true
    ended.value = null
    data.syncContacts()
    assertEquals(1, server.alive.size)
    assertEquals(1, phone.contacts.size)
    gone("Sync has stopped")
  }

  @Test fun editing_changesOnlyWhatWasChanged() {
    open(Wanted.Person(1))
    waitFor("Edit")
    click("Edit")
    waitFor("Edit contact")
    rule.onNodeWithText("Add email").performScrollTo().performClick()
    rule.onNodeWithText("Email").performScrollTo().performTextInput("a@b.am")
    click("Save")
    waitFor("a@b.am")
    assertEquals(card("Anna Bakery", "+374 77 123456").copy(emails = listOf(Entry("a@b.am", "Home"))), phone.contacts.getValue(1))
  }

  @Test fun theNumberBar_isThereBeforeAnythingIsTyped_andSettingsIsATab() {
    open()
    rule.onNodeWithText("Number or name").assertExists()
    press("2")
    rule.onNodeWithText("Number or name").assertDoesNotExist()
    signedOutAccount()
    click("Settings")
    waitFor("Off. Does more, on a server you own.")
  }

  @Test fun theFirstStart_saysWhatItIs_thenAsksToBeThePhoneApp_thenForWhatItNeeds() {
    signedOutAccount()
    show { OnboardingGate(DialerOnboarding) { Text("The app") } }
    waitFor("Calls and contacts together")
    click("Skip")
    waitFor("Your phone app")
    click("Not now")
    waitFor("What it needs from your phone")
    listOf("Contacts", "List of calls", "Phone (optional)", "Notifications (optional)").forEach { assertTrue(it, there(it)) }
    assertTrue(!there("The app"))
  }

  @Test fun callingWithoutThePermission_saysWhyFirst_andCallsNobody() {
    open(mayCall = false)
    waitFor("Anna Bakery")
    listOf("2", "6").forEach(::press)
    click("Call")
    waitFor("Allow phone?")
    assertEquals(emptyList<String>(), called)
    rule.onNodeWithText("26").assertExists()
  }

  @Test fun aCopiedNumber_isPasted_byTheButtonAndByHoldingTheBar() {
    val clipboard = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java)
    fun copy(text: String) = clipboard.setPrimaryClip(ClipData.newPlainText("", text))
    open()
    waitFor("Number or name")
    copy("Anna's: +374 (55) 98-76-54")
    press("Paste a number")
    waitFor("+37455987654")
    // Held, it copies and pastes; a complete number takes the old one's place.
    rule.onNodeWithText("+37455987654").performTouchInput { longClick() }
    waitFor("Copy")
    click("Copy")
    rule.waitUntil { clipboard.primaryClip?.getItemAt(0)?.text == "+37455987654" }
    copy("+1 202 555 0100")
    rule.onNodeWithText("+37455987654").performTouchInput { longClick() }
    waitFor("Paste")
    click("Paste")
    waitFor("+12025550100")
    // Empty, holding the bar pastes too.
    rule.onNodeWithContentDescription("Delete the last digit").performTouchInput { longClick() }
    waitFor("Number or name")
    copy("no digits")
    rule.onNodeWithText("Number or name").performTouchInput { longClick() }
    waitFor("Paste")
    click("Paste")
    waitFor("There is no number in what you copied.")
  }

  @Test fun theKeys_foldAway_byTheButtonAndByScrolling() {
    phone.log = phone.log + (0..20).map { LoggedCall(100L + it, "09111100$it", CallKind.Incoming, now - 86_400_000L * 2 - it * 100_000, 5) }
    open()
    waitFor("Anna Bakery")
    val five = rule.onAllNodesWithContentDescription("5")
    press("Hide the keys")
    rule.waitUntil { five.fetchSemanticsNodes().isEmpty() }
    rule.onNodeWithText("Call").assertDoesNotExist()
    press("Show the keys")
    rule.waitUntil { five.fetchSemanticsNodes().isNotEmpty() }
    press("5")
    press("Delete the last digit")
    waitFor("Anna Bakery")
    rule.onNodeWithText("Anna Bakery (2)").performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }
    rule.waitUntil { five.fetchSemanticsNodes().isEmpty() }
    // The tab brings them back.
    rule.onAllNodesWithText("Keypad").onLast().performClick()
    rule.waitUntil { five.fetchSemanticsNodes().isNotEmpty() }
  }

  // The call screen.

  private val did = CopyOnWriteArrayList<String>()
  private val control = object : CallControl {
    override fun answer(id: Int) { did += "answer $id" }
    override fun decline(id: Int) { did += "decline $id" }
    override fun end(id: Int) { did += "end $id" }
    override fun hold(id: Int, on: Boolean) { did += "hold $id $on" }
    override fun merge(id: Int) { did += "merge $id" }
    override fun tone(id: Int, key: Char) { did += "tone $id $key" }
    override fun sendWaiting(id: Int, send: Boolean) { did += "send $id $send" }
    override fun chooseSim(id: Int, sim: Sim) { did += "sim $id ${sim.name}" }
    override fun mute(on: Boolean) { did += "mute $on" }
    override fun route(route: Int) { did += "route $route" }
  }
  private var calls by mutableStateOf(emptyList<OneCall>())
  private fun showCall(vararg now: OneCall) {
    calls = now.toList()
    show { CallScreen(calls, Sound(), PeopleIndex(phone.people()), control, { emptyList() }, {}) }
  }

  @Test fun anIncomingCall_saysWho_andIsAnsweredOrDeclined() {
    showCall(OneCall(1, "5551234567", "", Phase.Ringing))
    rule.onNodeWithText(LONG.breakable()).assertIsDisplayed()
    click("Answer")
    click("Decline")
    assertEquals(listOf("answer 1", "decline 1"), did)
    calls = listOf(OneCall(1, "", "", Phase.Ringing))
    waitFor("Hidden number")
  }

  @Test fun whileTalking_everythingIsThere() {
    showCall(OneCall(1, "077123456", "", Phase.Active, since = System.currentTimeMillis() - 65_000, canHold = true))
    waitFor("1:0")
    click("Mute")
    click("Speaker")
    click("Hold")
    click("Keypad")
    press("5")
    click("End call")
    assertEquals(listOf("mute true", "route ${CallAudioState.ROUTE_SPEAKER}", "hold 1 true", "tone 1 5", "end 1"), did)
  }

  @Test fun aSecondCall_isSwappedAndMerged_andAWaitingOneAnswered() {
    showCall(OneCall(1, "077123456", "", Phase.Held), OneCall(2, "1", "", Phase.Active, canMerge = true))
    rule.onNodeWithText("On hold").assertIsDisplayed()
    click("Swap")
    click("Merge")
    calls = listOf(OneCall(2, "1", "", Phase.Active), OneCall(3, "5551234567", "", Phase.Waiting))
    waitFor("Answering puts the other call on hold.")
    click("Answer")
    assertEquals(listOf("hold 1 false", "merge 2", "answer 3"), did)
  }

  @Test fun aPauseInANumber_asksBeforeSendingTheRest() {
    showCall(OneCall(1, "1", "", Phase.Active, waitingDigits = "123"))
    waitFor("Send 123?")
    click("Send")
    assertEquals(listOf("send 1 true"), did)
  }
}
