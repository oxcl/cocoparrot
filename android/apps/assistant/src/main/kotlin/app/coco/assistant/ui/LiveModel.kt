package app.coco.assistant.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.LiveState
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.openCloud
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsLink
import app.coco.core.ui.SettingsNote

/** What there is, asked again each time the user comes back: it is chosen in another app. */
@Composable
private fun liveState(chatGpt: ChatGpt): LiveState {
  LifecycleResumeEffect(chatGpt) {
    chatGpt.check()
    onPauseOrDispose {}
  }
  return chatGpt.state.collectAsStateWithLifecycle().value
}

/** The first start: who talks is set in Coco Cloud. Goes on by itself once it is. */
@Composable
fun LiveModelStep(chatGpt: ChatGpt, onNext: () -> Unit) {
  val state = liveState(chatGpt)
  LaunchedEffect(state) { if (state == LiveState.In) onNext() }
  PromptScreen(
    "Its voice comes from Coco Cloud",
    when (state) {
      is LiveState.Out -> listOfNotNull(state.why, "Sign in to ChatGPT there once, for all your Coco apps. The assistant then talks with GPT Live, on your ChatGPT plan.").joinToString("\n\n")
      else -> "Asking Coco Cloud…"
    },
  ) {
    if (state !is LiveState.Out) return@PromptScreen
    OpenCloudButton()
    SecondaryButton(onNext, Modifier.fillMaxWidth()) { Text("Not now") }
  }
}

/** Its part of the settings: what there is, and the way to where it is chosen. */
@Composable
fun LiveModelLink(chatGpt: ChatGpt) {
  val state = liveState(chatGpt)
  val context = LocalContext.current
  SettingsLink("Live conversation", { openCloud(context, CocoCloud.LIVE) }) {
    Text(
      when (state) {
        LiveState.In -> "ChatGPT"
        LiveState.Asking -> "Asking Coco Cloud…"
        is LiveState.Out -> "Not set up"
      },
      style = MaterialTheme.typography.bodyLarge,
    )
    if (state is LiveState.Out && state.why != null) SettingsNote(state.why, error = true)
    SettingsNote("You choose it in Coco Cloud, for all your Coco apps.")
  }
}

/** To where the live model is chosen. [onOpen]: in place of just opening it. */
@Composable
fun OpenCloudButton(onOpen: (() -> Unit)? = null) {
  val context = LocalContext.current
  val cloud = remember { CocoCloud(context.applicationContext) }
  var here by remember { mutableStateOf(cloud.isHere()) }
  LifecycleResumeEffect(Unit) {
    here = cloud.isHere()
    onPauseOrDispose {}
  }
  PrimaryButton(onOpen ?: { openCloud(context, CocoCloud.LIVE) }, Modifier.fillMaxWidth()) {
    Text(if (here) "Open Coco Cloud" else "Install Coco Cloud")
  }
}
