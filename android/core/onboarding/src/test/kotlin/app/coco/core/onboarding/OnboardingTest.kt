package app.coco.core.onboarding

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.auth.PhoneAccount
import app.coco.core.cloud.CloudAccess
import app.coco.core.cloud.CloudState
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class OnboardingTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun slide(title: String) = Slide(title, "") { SlidePicture(Icons.Outlined.Cake, listOf(Icons.Outlined.Cake), it) }
  private val contacts = AppPermission(Icons.Outlined.Contacts, "Contacts", "For names.", listOf("android.permission.READ_CONTACTS"), required = true)

  @Before fun account() {
    CocoAuth.init(app, CocoAuthConfig(app = "test", appName = "Test", defaultAuthUrl = "", defaultServerUrl = "", debug = false))
  }

  private fun show(onboarding: Onboarding) = compose.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { OnboardingGate(onboarding) { Text("The app") } }
  }

  @Test fun slides_thenTheApp_andNeverAgain() {
    show(Onboarding("Test", listOf(slide("One"), slide("Two"))))
    compose.onNodeWithText("One").assertIsDisplayed()
    compose.onNodeWithText("Next").performClick()
    compose.onNodeWithText("Two").assertIsDisplayed()
    compose.onNodeWithText("Get started").performClick()
    compose.onNodeWithText("The app").assertIsDisplayed()
    assertTrue(OnboardingStore(app).done)
  }

  @Test fun back_goesThroughThePagesAgain() {
    val optional = AppPermission(Icons.Outlined.Contacts, "Contacts", "For names.", listOf("android.permission.READ_CONTACTS"))
    show(Onboarding("Test", listOf(slide("One"), slide("Two")), listOf(optional), own = listOf(OwnStep("own", { true }) { next -> TextButton(next) { Text("Own") } })))
    fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithText("Next").performClick()
    compose.onNodeWithText("Get started").performClick()
    compose.onNodeWithText("Own").performClick()
    compose.onNodeWithText("Contacts (optional)").assertIsDisplayed()
    back()
    compose.onNodeWithText("Own").assertIsDisplayed()
    back()
    compose.onNodeWithText("Two").assertIsDisplayed()
    back()
    compose.onNodeWithText("One").assertIsDisplayed()
    compose.onNodeWithText("Next").performClick()
    compose.onNodeWithText("Get started").performClick()
    compose.onNodeWithText("Own").assertIsDisplayed()
  }

  @Test fun aRequiredPermission_comesBeforeTheApp_anOwnStepBeforeIt() {
    show(Onboarding("Test", emptyList(), listOf(contacts), own = listOf(OwnStep("own", { true }) { next -> TextButton(next) { Text("Own") } })))
    compose.onNodeWithText("Own").performClick()
    compose.onNodeWithText("Contacts").assertIsDisplayed()
    compose.onNodeWithText("Continue").assertIsNotEnabled()
    compose.onNodeWithText("The app").assertDoesNotExist()
  }

  @Test fun whatIsAllowedAlready_isntAsked() {
    shadowOf(app).grantPermissions("android.permission.READ_CONTACTS")
    show(Onboarding("Test", emptyList(), listOf(contacts)))
    compose.onNodeWithText("The app").assertIsDisplayed()
  }

  @Test fun withoutARequiredOneLater_theAppWaits() {
    OnboardingStore(app).done = true
    show(Onboarding("Test", listOf(slide("One")), listOf(contacts)))
    compose.onNodeWithText("Contacts").assertIsDisplayed()
    compose.onNodeWithText("The app").assertDoesNotExist()
  }

  @Test fun anAppThatWasUpdated_isNotGreeted() {
    val info = app.packageManager.getPackageInfo(app.packageName, 0).apply { firstInstallTime = 1; lastUpdateTime = 2 }
    shadowOf(app.packageManager).installPackage(info)
    assertTrue(OnboardingStore(app).done)
  }

  @Test fun anUpdateInTheMiddle_doesntEndTheSteps() {
    assertFalse(OnboardingStore(app).done)
    val info = app.packageManager.getPackageInfo(app.packageName, 0).apply { firstInstallTime = 1; lastUpdateTime = 2 }
    shadowOf(app.packageManager).installPackage(info)
    assertFalse(OnboardingStore(app).done)
  }

  @Test fun theSteps_goInOrder_andOnlyThoseThatAreOpen() {
    val o = Onboarding("Test", emptyList(), own = listOf(OwnStep("own", { true }) {}))
    val seen = mutableListOf<String>()
    var step: String? = null
    while (true) step = o.stepsAfter(step) { it != TAKE_OVER }?.also { seen += it } ?: break
    assertEquals(listOf(SLIDES, "own", PERMISSIONS, SYNC, AI, NOTIFICATIONS), seen)
  }

  private fun showSyncPage(onboarding: Onboarding) = compose.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { SyncPage(onboarding, onWanted = {}, onSkip = {}) }
  }

  @Test fun sync_isAnExtraForAnAppThatWorksWithoutIt() {
    showSyncPage(Onboarding("Test", emptyList(), syncs = "your cakes"))
    compose.onNodeWithText("Everything works on this phone alone.", substring = true).assertIsDisplayed()
    compose.onNodeWithText("A free one is enough.", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Not now").assertIsDisplayed()
  }

  @Test fun whatAServerIsBesides_isSaidWithoutMakingItNeeded() {
    showSyncPage(Onboarding("Test", emptyList(), syncs = "your cakes", serverNote = "The server bakes."))
    compose.onNodeWithText("Everything works on this phone alone.", substring = true).assertIsDisplayed()
    compose.onNodeWithText("The server bakes.").assertIsDisplayed()
    compose.onNodeWithText("Not now").assertIsDisplayed()
    compose.onNodeWithText("A free one is enough.", substring = true).assertIsDisplayed()
  }

  @Test fun files_sayWhatTheyCost_beforeTheyAreTurnedOn() {
    var state by mutableStateOf(CloudState())
    var asked = 0
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { Column { FilesSection(state, "Pictures of cakes. It takes a card.", onTurnOn = { asked++ }, onStop = {}) } }
    }
    compose.onNodeWithText("Files").assertDoesNotExist()
    state = CloudState(files = false)
    compose.onNodeWithText("Pictures of cakes. It takes a card.").assertIsDisplayed()
    compose.onNodeWithText("Turn on files").performClick()
    compose.runOnIdle { assertEquals(1, asked) }
    state = CloudState(files = true)
    compose.onNodeWithText("Turn on files").assertDoesNotExist()
    compose.onNodeWithText("On").assertIsDisplayed()
  }

  @Test fun whatOtherAppsSettled_isPutTogether() {
    val access = CloudAccess("acc", "Mine")
    val account = PhoneAccount::class.java.declaredConstructors.first { it.parameterCount == 3 }.apply { isAccessible = true }.newInstance("me", "Coco Mail", "a") as PhoneAccount
    assertNull(PhoneSettings.merge(emptyList(), null))
    assertNull(PhoneSettings.merge(listOf(PhoneSettings("Coco Dialer")), null))
    assertEquals(
      PhoneSettings("Coco Pills", access, null, "unified"),
      PhoneSettings.merge(listOf(PhoneSettings("Coco Jobs", notifications = "unified"), PhoneSettings("Coco Pills", access)), account),
    )
    assertEquals(PhoneSettings("Coco Mail", null, account, null), PhoneSettings.merge(emptyList(), account))
  }
}
