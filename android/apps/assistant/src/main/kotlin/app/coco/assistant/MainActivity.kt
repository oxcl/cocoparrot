package app.coco.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog

/** The app itself is only the settings; the assistant is [AssistActivity]. */
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(AssistantBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(AssistantBrand.appName)
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          if (state is AccountState.SignedIn) MainNavigation() else CocoSignInScreen(CocoAuth.account, AssistantBrand.appName, onSignedIn = {})
        }
      }
    }
  }
}
