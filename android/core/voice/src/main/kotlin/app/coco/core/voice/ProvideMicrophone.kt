package app.coco.core.voice

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleStartEffect
import app.coco.core.auth.CocoAuth
import app.coco.core.onboarding.AppPermission
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.FormDialog
import app.coco.core.ui.LocalMicrophone
import app.coco.core.ui.Microphone

private val ForSpeaking = AppPermission(Icons.Outlined.Mic, "Microphone", "To write down what you say. It listens only while you speak into a field.", listOf(Manifest.permission.RECORD_AUDIO))

/**
 * Voice to text in the whole app: every shared field and search bar in [content] shows the microphone. [cloud] is the way to the
 * app's server, used while somebody is signed in; null for an app without one.
 */
@Composable
fun ProvideMicrophone(cloud: (() -> CloudVoice)?, content: @Composable () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val server by rememberUpdatedState(cloud)
  val phone = remember { PhoneDictation(context.applicationContext) }
  val mic = remember { AppMicrophone(scope, { server?.takeIf { CocoAuth.account.isSignedIn }?.invoke() }, { isOnline(context) }, phone, ::recording) }

  // Android's permission comes between the tap and the listening.
  var wanted by remember { mutableStateOf<Pair<Any, (String) -> Unit>?>(null) }
  val listen = rememberAccess(ForSpeaking) { wanted?.let { (field, onText) -> wanted = null; mic.listen(field, onText) } }
  val asking = remember(mic) {
    object : Microphone by mic {
      override fun listen(field: Any, onText: (String) -> Unit) { wanted = field to onText }
    }
  }
  LaunchedEffect(wanted) { if (wanted != null) listen() }

  // The sound ends when the app is left, and the screen stays on until then.
  LifecycleStartEffect(Unit) { onStopOrDispose { mic.done() } }
  val view = LocalView.current
  val busy = mic.hearing != null
  DisposableEffect(busy) {
    view.keepScreenOn = busy
    onDispose { view.keepScreenOn = false }
  }

  CompositionLocalProvider(LocalMicrophone provides asking, content = content)
  mic.problem?.let { Problem(it, onOpen = { phone.open(context) }, onDismiss = mic::dismiss) }
}

@Composable
private fun Problem(problem: VoiceProblem, onOpen: () -> Unit, onDismiss: () -> Unit) {
  when (problem) {
    is VoiceProblem.Nobody -> FormDialog(
      "Voice to text",
      confirm = if (problem.phone) "Open Coco Dictation" else "Get Coco Dictation",
      onConfirm = { onDismiss(); onOpen() },
      onDismiss = onDismiss,
      dismiss = "Not now",
    ) {
      if (problem.offline) Text("There is no connection to your server right now.")
      Text(
        if (problem.phone) "Coco Dictation can write down what you say on this phone itself. Get your language in it first."
        else "Coco Dictation writes down what you say on this phone itself, also without internet." + if (problem.offline) "" else " Your server can do it too, once voice to text is on in Coco Cloud.",
      )
    }
    is VoiceProblem.NotWritten -> FormDialog("That wasn't written down", "Try again", onConfirm = problem.again, onDismiss = onDismiss, dismiss = "Forget it") {
      Text(problem.reason)
      Text("Your recording is still here.")
    }
    is VoiceProblem.Broken -> Say(problem.reason, onDismiss)
    VoiceProblem.Silence -> Say("Nothing was heard", onDismiss)
  }
}

@Composable
private fun Say(text: String, onSaid: () -> Unit) {
  val context = LocalContext.current
  LaunchedEffect(text) {
    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    onSaid()
  }
}

private fun isOnline(context: Context): Boolean {
  val networks = context.getSystemService(ConnectivityManager::class.java)
  return networks.getNetworkCapabilities(networks.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}
