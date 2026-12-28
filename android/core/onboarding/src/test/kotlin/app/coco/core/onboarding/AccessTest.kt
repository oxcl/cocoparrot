package app.coco.core.onboarding

import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val CONTACTS = "android.permission.READ_CONTACTS"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class AccessTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val activity get() = compose.activity
  private val app get() = activity.application
  private val contacts = AppPermission(Icons.Outlined.Contacts, "Contacts", "For names.", listOf(CONTACTS))
  private var runs = 0

  @Before fun account() {
    CocoAuth.init(app, CocoAuthConfig(app = "test", appName = "Test", debug = false))
  }

  private fun button(permission: AppPermission = contacts) = compose.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) { TextButton(rememberAccess(permission) { runs++ }) { Text("Import") } }
  }

  /** By its action: Robolectric's touches don't reach the window of a sheet. */
  private fun press(button: String) {
    compose.onNodeWithText(button).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  /** What the person says to Android's question; [again]: Android would ask once more. */
  private fun answer(allowed: Boolean, again: Boolean = false) {
    if (allowed) shadowOf(app).grantPermissions(CONTACTS)
    shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(CONTACTS, again)
    val asked = shadowOf(activity).lastRequestedPermission
    compose.runOnUiThread { activity.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(if (allowed) 0 else -1)) }
    compose.waitForIdle()
  }

  private fun leaveAndComeBack() {
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitForIdle()
  }

  @Test fun aNameInCapitals_staysOne() {
    button(AppPermission(Icons.Outlined.Contacts, "SMS", "For messages.", listOf("android.permission.READ_SMS")))
    compose.onNodeWithText("Import").performClick()
    compose.onNodeWithText("Allow SMS?").assertIsDisplayed()
  }

  @Test fun allowedAlready_itJustGoes() {
    shadowOf(app).grantPermissions(CONTACTS)
    button()
    compose.onNodeWithText("Import").performClick()
    compose.runOnIdle { assertEquals(1, runs) }
  }

  @Test fun theReasonComesFirst_thenAndroid_thenWhatWasTouched_once() {
    button()
    compose.onNodeWithText("Import").performClick()
    compose.onNodeWithText("For names.").assertIsDisplayed()
    assertNull(shadowOf(activity).lastRequestedPermission)
    press("OK")
    answer(allowed = true)
    leaveAndComeBack()
    assertEquals(1, runs)
    compose.onNodeWithText("For names.").assertDoesNotExist()
  }

  @Test fun notNow_asksAndroidNothing() {
    button()
    compose.onNodeWithText("Import").performClick()
    press("Not now")
    compose.onNodeWithText("For names.").assertDoesNotExist()
    assertNull(shadowOf(activity).lastRequestedPermission)
    assertEquals(0, runs)
  }

  @Test fun no_isNotAskedAgainAtOnce() {
    button()
    compose.onNodeWithText("Import").performClick()
    press("OK")
    answer(allowed = false, again = true)
    compose.onNodeWithText("OK").assertDoesNotExist()
    assertEquals(0, runs)
  }

  @Test fun whenAndroidNoLongerAsks_itsSettingsOpen_andAllowedThereItGoesOn() {
    button()
    compose.onNodeWithText("Import").performClick()
    press("OK")
    answer(allowed = false)
    press("Open settings")
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(activity).nextStartedActivityForResult.intent.action)
    leaveAndComeBack()
    compose.onNodeWithText("Open settings").assertIsDisplayed() // nothing was changed there
    shadowOf(app).grantPermissions(CONTACTS)
    leaveAndComeBack()
    compose.onNodeWithText("Open settings").assertDoesNotExist()
    assertEquals(1, runs)
  }

  @Test fun atTheFirstStart_theCardAsks_andSaysWhatIsAllowed() {
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) { OnboardingGate(Onboarding("Test", emptyList(), listOf(contacts))) { Text("The app") } }
    }
    compose.onNodeWithText("Contacts (optional)").performClick()
    answer(allowed = false, again = true)
    compose.onNodeWithText("Allowed", substring = true).assertDoesNotExist()
    compose.onNodeWithText("Allow", substring = true).performClick()
    answer(allowed = true)
    compose.onNodeWithText("Allowed", substring = true).assertIsDisplayed()
    compose.onNodeWithText("The app").assertDoesNotExist()
    compose.onNodeWithText("Continue").performClick()
    compose.onNodeWithText("The app").assertIsDisplayed()
  }

  @Test fun atTheFirstStart_withoutAnOptionalOne_itGoesOn() {
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) { OnboardingGate(Onboarding("Test", emptyList(), listOf(contacts))) { Text("The app") } }
    }
    compose.onNodeWithText("Continue").performClick()
    compose.onNodeWithText("The app").assertIsDisplayed()
    assertNull(shadowOf(activity).lastRequestedPermission)
  }

  @Test fun aPermissionThatCameWithAnUpdate_isAskedForOnce() {
    val old = AppPermission(Icons.Outlined.Contacts, "Calls", "For calls.", listOf("android.permission.READ_CALL_LOG"))
    OnboardingStore(app).run { done = true; asked = setOf(old.id) }
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) { OnboardingGate(Onboarding("Test", emptyList(), listOf(old, contacts))) { Text("The app") } }
    }
    compose.onNodeWithText("The app").assertExists()
    compose.onNodeWithText("For names.").assertIsDisplayed()
    compose.onNodeWithText("For calls.").assertDoesNotExist()
    press("Not now")
    compose.onNodeWithText("For names.").assertDoesNotExist()
    assertTrue(contacts.id in OnboardingStore(app).asked)
  }

  @Test fun aQuestionInPlaceOfTheApp_bringsItBackWhereItWas() {
    var allowed = true
    val must = AppPermission(Icons.Outlined.Contacts, "Contacts", "For names.", listOf(CONTACTS), required = true, granted = { allowed })
    OnboardingStore(app).run { done = true; asked = setOf(must.id) }
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) {
        OnboardingGate(Onboarding("Test", emptyList(), listOf(must))) {
          var page by rememberSaveable { mutableStateOf("First") }
          TextButton({ page = "Second" }) { Text(page) }
        }
      }
    }
    compose.onNodeWithText("First").performClick()
    allowed = false
    leaveAndComeBack()
    compose.onNodeWithText("Second").assertDoesNotExist()
    allowed = true
    leaveAndComeBack()
    compose.onNodeWithText("Second").assertIsDisplayed()
  }

  @Test fun whatIsNotNeededYet_isAskedForOnceItIs() {
    var needed = false
    val later = AppPermission(Icons.Outlined.Contacts, "Contacts", "For names.", listOf(CONTACTS), needed = { needed })
    var shown by mutableStateOf(true)
    compose.setContent {
      CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) { if (shown) OnboardingGate(Onboarding("Test", emptyList(), listOf(later))) { Text("The app") } }
    }
    // The first start is over without a question.
    compose.onNodeWithText("The app").assertExists()
    compose.onNodeWithText("For names.").assertDoesNotExist()
    assertTrue(later.id !in OnboardingStore(app).asked)
    shown = false
    compose.waitForIdle()
    needed = true
    shown = true
    compose.onNodeWithText("For names.").assertIsDisplayed()
  }
}
