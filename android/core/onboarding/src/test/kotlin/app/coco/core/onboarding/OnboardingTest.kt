package app.coco.core.onboarding

import android.app.Application
import android.content.Context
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
import app.coco.core.cloud.CloudSync
import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.items.CocoItem
import app.coco.core.network.CocoHttp
import app.coco.core.network.ServerRefusal
import app.coco.core.push.CocoPush
import app.coco.core.push.PushHandler
import app.coco.core.push.PushRegistration
import app.coco.core.push.PushStatus
import app.coco.core.push.PushTransport
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    CocoAuth.init(app, CocoAuthConfig(app = "test", appName = "Test", debug = false))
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
    while (true) step = o.stepsAfter(step) { true }?.also { seen += it } ?: break
    assertEquals(listOf(SLIDES, "own", PERMISSIONS, CLOUD_STEP, NOTIFICATIONS), seen)
  }

  private class Way(override val id: String, override val title: String) : PushTransport {
    override val summary = ""
    override val rank = 50
    override val status = MutableStateFlow(PushStatus(""))
    override suspend fun registration(context: Context) = PushRegistration(id)
    override fun start(context: Context) = Unit
    override fun stop(context: Context) = Unit
  }

  private fun showNotifications(receives: Boolean): () -> Boolean {
    CocoPush.init(app, object : PushHandler {
      override fun onItem(context: Context, item: CocoItem) = Unit
      override fun onRegistrationChanged(context: Context) = Unit
    }, listOf(Way("unified", "Coco Cloud"), Way("socket", "Always connected")), kv = MemoryKeyValueStore(), found = emptyList())
    var done = false
    compose.setContent { CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { NotificationsStep("Why", { done = true }) { receives } } }
    compose.waitForIdle()
    return { done }
  }

  @Test fun notifications_areTheHubs_withoutAQuestion_whenItReceives() {
    val done = showNotifications(receives = true)
    compose.onNodeWithText("How should notifications arrive?").assertDoesNotExist()
    assertEquals("unified", CocoPush.choice.value)
    assertTrue(done())
  }

  @Test fun notifications_areAsked_whenTheHubIsOnlyThereForAlarms() {
    val done = showNotifications(receives = false)
    compose.onNodeWithText("How should notifications arrive?").assertIsDisplayed()
    assertEquals(null, CocoPush.choice.value)
    assertFalse(done())
  }

  private fun showCloud(onboarding: Onboarding, getCloud: Boolean = false) {
    CocoAuth.init(compose.activity.application, CocoAuthConfig(app = "test", appName = "Test", debug = false))
    CloudSync.init(compose.activity.application, CocoAuth.account)
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { CloudOf(onboarding, CloudSync.shared, onBack = null, onDone = {}, onSkip = {}, getCloud = getCloud) }
    }
  }

  @Test fun cocoCloud_saysWhatIsGained_andWhoseTheServerIs() {
    showCloud(Onboarding("Test", emptyList(), syncs = "your cakes", ai = "bakes", serverNote = "The server bakes."))
    for (text in listOf("Your cakes on your other phones and in the browser", "It bakes", "A server you own, free on Cloudflare", "The server bakes.")) compose.onNodeWithText(text).assertExists()
    compose.onNodeWithText("Not now").assertIsDisplayed()
    compose.onNodeWithText("Install Coco Cloud").assertDoesNotExist()
    compose.onNodeWithText("Turn on Coco Cloud").performClick()
    compose.onNodeWithText("Install Coco Cloud").assertExists()
  }

  @Test fun whoWasToldThatCocoCloudIsMissing_seesAtOnceWhatItIs() {
    showCloud(Onboarding("Test", emptyList(), syncs = "your cakes"), getCloud = true)
    compose.onNodeWithText("Install Coco Cloud").assertExists()
  }

  @Test fun files_sayWhatTheyCost_andAreTurnedOnInCocoCloud() {
    var on by mutableStateOf<Boolean?>(null)
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Cake, Accents.Blue)) { Column { FilesSection(on, "Pictures of cakes. It takes a card.") } }
    }
    compose.onNodeWithText("Files").assertDoesNotExist()
    on = false
    compose.onNodeWithText("Pictures of cakes. It takes a card.").assertIsDisplayed()
    compose.onNodeWithText("Turn on in Coco Cloud").assertIsDisplayed()
    on = true
    compose.onNodeWithText("Turn on in Coco Cloud").assertDoesNotExist()
    compose.onNodeWithText("On").assertIsDisplayed()
  }

  @Test fun whatTheServerRefuses_isSaidInEveryApp_andCanWait() {
    show(Onboarding("Test", emptyList()))
    val client = CocoHttp.client("https://a.test", MockEngine { respond("""{"error":"${if (it.url.encodedPath == "/old") "app_too_old" else "app_off"}"}""", if (it.url.encodedPath == "/old") HttpStatusCode.UpgradeRequired else HttpStatusCode.NotFound) })
    runBlocking { runCatching { client.get("old") } }
    compose.onNodeWithText("Get the new version").assertIsDisplayed()
    compose.onNodeWithText("Not now").performClick()
    compose.onNodeWithText("Get the new version").assertDoesNotExist()
    runBlocking { runCatching { client.get("off") } }
    compose.onNodeWithText("Test is turned off").assertIsDisplayed()
    ServerRefusal.over()
    compose.onNodeWithText("Test is turned off").assertDoesNotExist()
  }
}
