package app.coco.core.auth

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h700dp-xhdpi")
class PhoneAccountsTest {
  @get:Rule val rule = createComposeRule()

  private val ann = PhoneAccount("ann", "Coco Mail", "mail.signin")
  private val family = PhoneAccount("family", "Coco Calendar", "calendar.signin")
  private var continued: PhoneAccount? = null

  private fun show(vararg accounts: PhoneAccount) = rule.setContent {
    CocoTheme(CocoBrand("Test", Icons.Outlined.Notifications, Accents.Blue)) {
      Surface {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          PhoneAccounts(SignInController.State(phoneAccounts = accounts.toList()), onContinue = { continued = it }, onOther = {})
        }
      }
    }
  }

  @Test fun oneAccount_isOneTapAway() {
    show(ann)
    rule.onNodeWithText("Signed in to Coco Mail on this phone").assertExists()
    rule.onNodeWithText("Continue as ann").performClick()
    assertEquals(ann, continued)
  }

  @Test fun whenTheAppsDiffer_theChosenAccountIsUsed() {
    show(ann, family)
    rule.onNodeWithText("family").performClick()
    rule.onNodeWithText("Continue as family").performClick()
    assertEquals(family, continued)
  }
}
