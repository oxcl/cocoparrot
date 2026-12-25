package app.coco.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.chat.ChatModel
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog

/** The app: the conversations with Coco, in writing, and the settings. The voice assistant is [AssistActivity]. */
class MainActivity : ComponentActivity() {
  private val chat: ChatModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(AssistantBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(AssistantBrand.appName)
          NewVersionDialog(AssistantBrand.appName)
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          if (state is AccountState.SignedIn) MainNavigation(chat) else CocoSignInScreen(CocoAuth.account, AssistantBrand.appName, onSignedIn = {})
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    (application as AssistantApp).phone.front = this
    chat.inSight = true
  }

  override fun onStop() {
    super.onStop()
    (application as AssistantApp).phone.run { if (front === this@MainActivity) front = null }
    chat.inSight = false
  }
}
