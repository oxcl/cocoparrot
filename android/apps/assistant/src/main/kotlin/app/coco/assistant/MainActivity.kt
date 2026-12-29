package app.coco.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.coco.assistant.ui.assistantOnboarding
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog

/** The app: what was talked about, and the settings. The assistant itself is [AssistActivity]. */
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = AssistantApp.of(this)
    setContent {
      CocoTheme(AssistantBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(AssistantBrand.appName)
          NewVersionDialog(AssistantBrand.appName)
          OnboardingGate(remember { assistantOnboarding(app) }) { MainNavigation(app) }
        }
      }
    }
  }
}
