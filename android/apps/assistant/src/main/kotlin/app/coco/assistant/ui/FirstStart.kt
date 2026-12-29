package app.coco.assistant.ui

import android.Manifest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import app.coco.assistant.AssistantApp
import app.coco.assistant.AssistantBrand
import app.coco.assistant.account.LoginState
import app.coco.assistant.voice.VoiceState
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.Onboarding
import app.coco.core.onboarding.OwnStep
import app.coco.core.onboarding.Slide
import app.coco.core.onboarding.SlidePicture

/** Asked for by what needs it first: recording the voice, or the first conversation. */
val ForMicrophone = AppPermission(Icons.Outlined.Mic, "Microphone", "To hear you while its card is open, and never otherwise.", listOf(Manifest.permission.RECORD_AUDIO))

/** What Coco Assistant says and asks at its first start. */
fun assistantOnboarding(app: AssistantApp) = Onboarding(
  appName = AssistantBrand.appName,
  slides = listOf(
    Slide("Just talk", "Ask anything and it answers aloud, in your language. Speak into it whenever you like: it stops and listens.") {
      SlidePicture(Icons.Outlined.Mic, listOf(Icons.Outlined.Forum, Icons.Outlined.Bolt, Icons.Outlined.AutoAwesome), it)
    },
    Slide("It gets things done", "It looks things up on the web, opens apps, sets alarms and timers and turns on the light.") {
      SlidePicture(Icons.Outlined.PhoneAndroid, listOf(Icons.Outlined.Search, Icons.Outlined.Alarm, Icons.Outlined.Bolt), it)
    },
    Slide("It listens to you", "It knows your voice, so other people around don't disturb it. Your voice and your conversations are kept on this phone.") {
      SlidePicture(Icons.Outlined.RecordVoiceOver, listOf(Icons.Outlined.People, Icons.Outlined.Lock, Icons.Outlined.Mic), it)
    },
  ),
  own = listOf(
    OwnStep("chatgpt", needed = { app.chatGpt.state.value != LoginState.In }) { ConnectChatGptStep(app.chatGpt, it) },
    OwnStep("voice", needed = { app.voice.state.value == VoiceState.None }) { RecordVoicePage(app.voice, "Not now", it) },
  ),
)
