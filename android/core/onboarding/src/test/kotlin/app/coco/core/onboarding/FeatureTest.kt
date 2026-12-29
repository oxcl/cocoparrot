package app.coco.core.onboarding

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.AiWorks
import app.coco.core.cloud.CloudState
import app.coco.core.cloud.ServerInfo
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class FeatureTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private var setUps = 0
  private var runs = 0

  @Before fun account() {
    CocoAuth.init(compose.activity.application, CocoAuthConfig(app = "test", appName = "Test", debug = false))
  }

  private fun show() = compose.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Contacts, Accents.Blue)) {
      TextButton(rememberFeature(translationFeature("Texts"), { setUps++ }) { runs++ }) { Text("Translate") }
    }
  }

  private fun press(button: String) {
    compose.onNodeWithText(button).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitForIdle()
  }

  @Test fun theServerComesFirst_thenAi() {
    assertEquals(Missing.Server, missing(AiPart.Text, signedIn = false, cloud = null))
    fun works(text: Boolean) = CloudState(info = ServerInfo(ai = AiWorks(text = text)))
    assertEquals(Missing.Ai, missing(AiPart.Text, signedIn = true, works(false)))
    assertNull(missing(AiPart.Text, signedIn = true, works(true)))
    assertNull(missing(null, signedIn = true, works(false)))
  }

  @Test fun whatTheServerHasntSaidYet_isLeftToIt() {
    assertNull(missing(AiPart.Text, signedIn = true, CloudState()))
  }

  @Test fun itIsIntroduced_andLeadsToTheSetUp() {
    show()
    compose.onNodeWithText("Translate").performClick()
    compose.onNodeWithText("Read it in your language").assertIsDisplayed()
    press("Install Coco Cloud")
    compose.onNodeWithText("Read it in your language").assertDoesNotExist()
    assertEquals(1, setUps)
    assertEquals(0, runs)
  }

  @Test fun notNow_setsNothingUp() {
    show()
    compose.onNodeWithText("Translate").performClick()
    press("Not now")
    compose.onNodeWithText("Read it in your language").assertDoesNotExist()
    assertEquals(0, setUps + runs)
  }
}
