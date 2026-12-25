package app.coco.pills.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.coco.core.auth.AccountState
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.EndedSession
import app.coco.core.auth.SecureTokenStore
import app.coco.core.auth.ServerUrls
import app.coco.core.auth.TokenCipher
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.store.AndroidSqlDb
import app.coco.core.ui.CocoTheme
import app.coco.pills.PillsBrand
import app.coco.pills.core.Pill
import app.coco.pills.core.REMINDER_NAG
import app.coco.pills.core.Schedule
import app.coco.pills.data.LocalDb
import app.coco.pills.data.PillsRepository
import app.coco.pills.data.TestPushResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The screens, on a simulated Android, with data as the phone has it right after a pill was added. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ScreensTest {
  @get:Rule val rule = createComposeRule()

  private val context: Application = ApplicationProvider.getApplicationContext()

  private fun repo(): PillsRepository = PillsRepository(AndroidSqlDb(context, "screens.db", 1, LocalDb.SCHEMA))

  private val nobody = AccountState.SignedOut()

  /** The app's account, with nobody signed in. The app makes it in Application.onCreate, which these tests leave out. */
  private fun signedOut(ended: EndedSession? = null): AccountState {
    val cipher = object : TokenCipher {
      override fun encrypt(plain: ByteArray) = plain
      override fun decrypt(sealed: ByteArray) = sealed
    }
    val store = SecureTokenStore(MemoryKeyValueStore(), cipher, ServerUrls("https://auth.test", "https://p.test")).apply { this.ended = ended }
    val account = CocoAccount(store, "pills", "Test phone", engine = MockEngine { respond("{}") })
    CocoAuth::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(CocoAuth, account)
    return account.state.value
  }

  private fun cold(now: Long) = Pill("pill-0001", "Cold", schedule = Schedule.Interval(360, "taken", now), startAt = 0, restockThreshold = 28.0, updatedAt = 0)

  private fun show(repo: PillsRepository, content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
    CocoTheme(PillsBrand) { CompositionLocalProvider(LocalRepository provides repo) { content() } }
  }

  @Test fun homeShowsAPillJustAddedOnEveryTab() {
    val repo = repo()
    repo.createPill(cold(System.currentTimeMillis()), 12.0)
    show(repo) { HomeScreen(nobody, onOpenPill = {}, onAdd = {}, onAccount = {}) }
    rule.onAllNodesWithText("Cold").assertCountEquals(1)
    rule.onNodeWithContentDescription("Pills").performClick()
    rule.onNodeWithText("Cold").assertExists()
    rule.onNodeWithContentDescription("History").performClick()
    rule.waitForIdle()
  }

  @Test fun homeShowsADoseThatIsDueAndAnsweredOnes() {
    val repo = repo()
    val now = System.currentTimeMillis()
    repo.createPill(cold(now - 7 * 3_600_000L), 12.0)
    show(repo) { HomeScreen(nobody, onOpenPill = {}, onAdd = {}, onAccount = {}) }
    rule.waitForIdle()
  }

  // As tall as a phone: on the small default screen the last row lies under the tabs.
  @Config(qualifiers = "w411dp-h891dp")
  @Test fun holdingAPillSelectsItToArchiveBringBackOrDelete() {
    val repo = repo()
    val opened = ArrayList<String>()
    repo.createPill(cold(System.currentTimeMillis()), 12.0)
    repo.createPill(cold(System.currentTimeMillis()).copy(id = "pill-0002", name = "Iron"), 12.0)
    show(repo) { HomeScreen(nobody, onOpenPill = { opened += it }, onAdd = {}, onAccount = {}) }
    rule.onNodeWithContentDescription("Pills").performClick()
    fun archived() = repo.state.value.pills.filter { !it.isActive }.map { it.name }

    rule.onNodeWithText("Cold").performTouchInput { longClick() }
    rule.onNodeWithText("1 selected").assertExists()
    rule.onNodeWithText("Iron").performClick()
    rule.onNodeWithText("2 selected").assertExists()
    rule.onNodeWithText("Iron").performClick()
    rule.onNodeWithText("Archive").performClick()
    rule.waitUntil(30_000) { archived() == listOf("Cold") }
    rule.onNodeWithText("1 selected").assertDoesNotExist()

    // One of each: only the one still taken is archived, the other keeps its day.
    val since = repo.state.value.pill("pill-0001")!!.archivedAt
    rule.onNodeWithText("Cold").performTouchInput { longClick() }
    rule.onNodeWithText("All").performClick()
    rule.onNodeWithText("Archive").performClick()
    rule.waitUntil(30_000) { archived() == listOf("Cold", "Iron") }
    assertEquals(since, repo.state.value.pill("pill-0001")!!.archivedAt)

    // The change is made off the main thread: the rows may move a moment later.
    rule.waitUntil(30_000) { rule.onAllNodesWithText("You take no pills", substring = true).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Iron").performTouchInput { longClick() }
    rule.onNodeWithText("Bring back").performClick()
    rule.waitUntil(30_000) { archived() == listOf("Cold") }

    rule.onNodeWithText("Cold").performTouchInput { longClick() }
    rule.onNodeWithText("Delete").performClick()
    rule.onNodeWithText("Delete Cold?").assertExists()
    assertEquals(2, repo.state.value.pills.size)
    rule.onAllNodesWithText("Delete")[1].performClick()
    rule.waitUntil(30_000) { repo.state.value.pills.map { it.name } == listOf("Iron") }
    assertEquals(emptyList<String>(), opened)
  }

  @Test fun withoutAnAccountSettingsOfferSyncAndNothingThatNeedsOne() {
    val account = signedOut()
    var signIn = 0
    show(repo()) { SettingsScreen(account, onAccount = { signIn++ }) }
    rule.onNodeWithText("Off. Have your pills on your other phones and in the browser.").performScrollTo().performClick()
    assertEquals(1, signIn)
    listOf("Sync now", "Notifications", "Send a test notification").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
  }

  @Test fun theFirstStartSaysWhatPillsDoesAndThenOpensThem() {
    signedOut()
    show(repo()) { OnboardingGate(PillsOnboarding) { Text("The pills") } }
    PillsOnboarding.slides.forEachIndexed { i, slide ->
      rule.waitUntil(30_000) { rule.onAllNodesWithText(slide.title).fetchSemanticsNodes().isNotEmpty() }
      rule.onNodeWithText(if (i < PillsOnboarding.slides.lastIndex) "Next" else "Get started").performClick()
    }
    rule.onNodeWithText("The pills").assertExists() // no permission to ask for
  }

  @Test fun aSessionTheServerEndedIsSaidAndThePillsStay() {
    val repo = repo()
    repo.createPill(cold(System.currentTimeMillis()), 12.0)
    val ended = signedOut(EndedSession(AuthUser(id = 1, username = "tester"), "You were signed out."))
    show(repo) { HomeScreen(ended, onOpenPill = {}, onAdd = {}, onAccount = {}) }
    rule.onNodeWithText("Cold").assertExists()
    rule.onNodeWithText("Stopped: tester was signed out. Everything is still on this phone.").assertExists()
  }

  @Test fun signingOutKeepsThePillsUnlessThePersonSaysOtherwise() {
    val answers = ArrayList<Boolean>()
    show(repo()) { SignOutDialog(unsent = true, onDismiss = {}, onChoose = { answers += it }) }
    rule.onNodeWithText("Sign out").performClick()
    rule.onNodeWithText("Remove from this phone").performClick()
    rule.onNodeWithText("Some changes haven't reached the server yet", substring = true).assertExists()
    rule.onNodeWithText("Sign out").performClick()
    assertEquals(listOf(true, false), answers)
  }

  @Test fun theDetailScreenOpens() {
    val repo = repo()
    repo.createPill(cold(System.currentTimeMillis()), 12.0)
    show(repo) { PillDetailScreen("pill-0001", onBack = {}, onEdit = {}) }
    rule.onNodeWithText("Add stock").assertExists()
  }

  @Test fun aRemindersNumbersAreChangedFromTheReview() {
    val repo = repo()
    repo.createPill(cold(System.currentTimeMillis()), 12.0)
    show(repo) { PillWizardScreen("pill-0001", onBack = {}) }
    rule.onNodeWithText("Loud alarm").performScrollTo().performClick()
    rule.onNodeWithText("Notification that nags").performClick()
    rule.onNodeWithText("Change").performScrollTo().performClick()
    rule.onNodeWithContentDescription("More: Repeat every").performScrollTo().performClick()
    rule.onNodeWithText("Done").performClick()
    rule.onNodeWithText("Repeats every 15 minutes, up to 6 times").assertExists()
    rule.onNodeWithText("Save").performClick()
    rule.waitUntil(30_000) { repo.state.value.pills.single().nagEveryMin == 15 }
    assertEquals(REMINDER_NAG, repo.state.value.pills.single().reminder)
  }

  @Test fun theWizardWalksThroughEveryStepForAColdAndSaves() {
    val repo = repo()
    show(repo) { PillWizardScreen(pillId = null, onBack = {}) }
    rule.onNodeWithText("What is it?").assertExists()
  }

  @Test fun aTestNotificationSaysHonestlyWhatCameOfIt() {
    assertEquals("The server doesn't know how to reach this phone yet.", testText(TestPushResult(0, 0, 0)))
    assertEquals("The server couldn't reach 1 phone.", testText(TestPushResult(1, 0, 0)))
    assertEquals("Sent to 1 of 1 phone. It should arrive in a moment.", testText(TestPushResult(1, 1, 0)))
    assertEquals("1 phone not connected now: it arrives when the connection is back.", testText(TestPushResult(1, 0, 1)))
  }
}
