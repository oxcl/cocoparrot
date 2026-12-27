package app.coco.dictation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.core.voice.ProvideMicrophone
import app.coco.dictation.ui.HomeScreen

val DictationBrand = CocoBrand("Coco Dictation", Icons.Outlined.GraphicEq, Accents.Blue)

private val DictationOnboarding = Onboarding(
  appName = DictationBrand.appName,
  slides = listOf(
    Slide("Speak, and it is written", "The words appear while you say them, in every Coco app.") {
      SlidePicture(Icons.Outlined.Mic, listOf(Icons.Outlined.Edit, Icons.Outlined.Search, Icons.Outlined.GraphicEq), it)
    },
    Slide("On this phone alone", "It works without internet, and what you say never leaves the phone. Get the languages you speak, once.") {
      SlidePicture(Icons.Outlined.PhoneAndroid, listOf(Icons.Outlined.CloudOff, Icons.Outlined.Lock, Icons.Outlined.Translate), it)
    },
  ),
)

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val languages = DictationApp.of(this).languages
    setContent {
      CocoTheme(DictationBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(DictationBrand.appName)
          NewVersionDialog(DictationBrand.appName)
          OnboardingGate(DictationOnboarding) { ProvideMicrophone(cloud = null) { HomeScreen(languages) } }
        }
      }
    }
  }
}
