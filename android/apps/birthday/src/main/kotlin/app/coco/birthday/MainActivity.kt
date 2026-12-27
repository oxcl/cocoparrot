package app.coco.birthday

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.coco.birthday.ui.BirthdayOnboarding
import app.coco.birthday.ui.ContactImportOffer
import app.coco.birthday.ui.LocalData
import app.coco.birthday.ui.LocalMessages
import app.coco.birthday.ui.OtherAccountsPeople
import app.coco.birthday.ui.rememberMessages
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.core.voice.ProvideMicrophone

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = BirthdayApp.of(this)
    setContent {
      CocoTheme(BirthdayBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(BirthdayBrand.appName)
          NewVersionDialog(BirthdayBrand.appName)
          CompositionLocalProvider(LocalData provides app.data, LocalMessages provides rememberMessages()) {
            OnboardingGate(BirthdayOnboarding) {
              ProvideMicrophone({ app.api.voice }) { MainNavigation() }
              ContactImportOffer()
              OtherAccountsPeople(app)
            }
          }
        }
      }
    }
  }
}
