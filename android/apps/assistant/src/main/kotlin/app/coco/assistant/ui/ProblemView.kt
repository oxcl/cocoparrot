package app.coco.assistant.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.assistant.call.Problem
import app.coco.core.common.CocoTime
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import java.time.Instant
import java.time.ZoneId

private class Words(val icon: ImageVector, val title: String, val text: String)

private fun words(problem: Problem, context: Context) = when (problem) {
  is Problem.Limit -> Words(
    Icons.Outlined.HourglassEmpty,
    "Voice limit reached",
    "You've used up your ChatGPT plan's voice time for now.\n" + (problem.until?.let { "It's back ${at(it, context)}." } ?: "Try again later."),
  )
  Problem.ChatGpt -> Words(Icons.Outlined.Link, "Connect ChatGPT", "Coco talks through your ChatGPT plan. Connect it once in the app.")
  Problem.SignIn -> Words(Icons.Outlined.Person, "Sign in first", "Open Coco Assistant and sign in to your Coco account.")
  Problem.Microphone -> Words(Icons.Outlined.MicOff, "Coco can't hear you", "Allow the microphone for Coco Assistant in the phone's settings.")
  Problem.MicrophoneBusy -> Words(Icons.Outlined.MicOff, "The microphone is busy", "Another app may be using it, or a phone call is running.")
  Problem.Offline -> Words(Icons.Outlined.CloudOff, "Can't connect", "Check your internet connection and try again.")
  Problem.Lost -> Words(Icons.Outlined.CloudOff, "The connection was lost", "Try again when your internet is steadier.")
  Problem.Failed -> Words(Icons.Outlined.ErrorOutline, "That didn't work", "Coco's voice isn't available right now. Try again in a moment.")
}

/** "at 16:05", or "on Dec 26 at 16:05" when that isn't today. */
fun at(time: Long, context: Context): String {
  val clock = "at ${CocoTime.short(time, now = time, use24Hour = DateFormat.is24HourFormat(context))}"
  val day = { t: Long -> Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate() }
  return if (day(time) == day(System.currentTimeMillis())) clock else "on ${CocoTime.short(context, time)} $clock"
}

/** What is wrong and what to do about it, in plain words. */
@Composable
fun ProblemView(problem: Problem, modifier: Modifier = Modifier) {
  val words = words(problem, LocalContext.current)
  val scheme = MaterialTheme.colorScheme
  Column(
    modifier.fillMaxWidth().padding(horizontal = 24.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Surface(Modifier.padding(bottom = 8.dp), shape = MaterialTheme.shapes.large, color = scheme.primaryContainer, contentColor = scheme.primary) {
      Icon(words.icon, null, Modifier.padding(14.dp).size(28.dp))
    }
    Text(words.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(words.text, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
  }
}

/** The one step that helps with it. A used-up limit has none but waiting, so there it is only offered quietly. */
@Composable
fun ProblemButton(problem: Problem, onRetry: () -> Unit, onOpenApp: () -> Unit, onOpenSettings: () -> Unit) = when (problem) {
  is Problem.Limit -> SecondaryButton(onRetry, Modifier.fillMaxWidth()) { Text("Try again") }
  Problem.ChatGpt, Problem.SignIn -> PrimaryButton(onOpenApp, Modifier.fillMaxWidth()) { Text("Open Coco Assistant") }
  Problem.Microphone -> PrimaryButton(onOpenSettings, Modifier.fillMaxWidth()) { Text("Open settings") }
  else -> PrimaryButton(onRetry, Modifier.fillMaxWidth()) { Text("Try again") }
}
