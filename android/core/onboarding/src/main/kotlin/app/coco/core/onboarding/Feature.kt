package app.coco.core.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.AiPart
import app.coco.core.cloud.CloudState
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CocoHub
import app.coco.core.common.CocoApps
import app.coco.core.ui.FeatureSheet

/**
 * Something an app can do once the person has a server, and with [ai] also somebody who does that part of AI. It is shown where it
 * would be used, set up or not, and says what it is by itself when it is touched: a [demo] made of the app's own components, a
 * [title] and one or two sentences.
 */
class Feature(val title: String, val text: String, val ai: AiPart? = null, val demo: @Composable () -> Unit)

/** What a [Feature] still lacks, in the order in which it is set up. */
internal enum class Missing(val needs: String, val button: String) {
  Server("It needs a server of your own. Coco sets it up for you, and a free Cloudflare account is enough.", "Set up server"),
  Ai("It needs AI, which you turn on in Coco Hub, for all Coco apps at once.", "Set up AI"),
}

/** Null when nothing is, as far as the app can tell: on a server that was set up by hand it can't look, and the server says it. */
internal fun missing(ai: AiPart?, signedIn: Boolean, cloud: CloudState?): Missing? = when {
  !signedIn -> Missing.Server
  ai == null || cloud?.access == null || cloud.ai == null -> null
  (cloud.ai!![ai] ?: AiChoice.Off) == AiChoice.Off -> Missing.Ai
  else -> null
}

/**
 * For what the person just touched and is a [feature]. The returned function runs [onReady] at once when everything is there. Else a
 * sheet introduces it and offers to set up what is missing: the server on [onSetUp], which opens [SetUpPage] as a destination of the
 * app, then AI in Coco Hub. Once all is there [onReady] goes on by itself. Declined, nothing happens until it is touched again.
 */
@Composable
fun rememberFeature(feature: Feature, onSetUp: () -> Unit, onReady: () -> Unit): () -> Unit {
  val context = LocalContext.current
  val sync = CloudSync.sharedOrNull
  val go by rememberUpdatedState(onReady)
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val cloud = sync?.state?.collectAsStateWithLifecycle()?.value
  val missing = missing(feature.ai, account is AccountState.SignedIn, cloud)
  var asking by rememberSaveable { mutableStateOf(false) }
  // What they went to set up. It outlives the screen, which is gone while they do it.
  var settingUp by rememberSaveable { mutableStateOf<Missing?>(null) }
  val cameBack = remember { settingUp != null }

  LaunchedEffect(missing, settingUp) {
    val wanted = settingUp ?: return@LaunchedEffect
    when {
      missing == null -> { settingUp = null; go() }
      missing != wanted -> { settingUp = null; asking = true } // the next step
      cameBack -> settingUp = null // they left it
    }
  }
  LifecycleResumeEffect(settingUp) {
    if (settingUp == Missing.Ai) sync?.lookAgain()
    onPauseOrDispose {}
  }

  if (asking && missing != null) FeatureSheet(
    feature.title, feature.text, missing.needs, missing.button,
    onSetUp = {
      asking = false
      settingUp = missing
      when (missing) {
        Missing.Server -> onSetUp()
        Missing.Ai -> CocoHub(context.applicationContext).let { if (it.isHere()) it.open(context, CocoHub.AI) else CocoApps.getHub(context) }
      }
    },
    onDismiss = { asking = false },
    demo = feature.demo,
  )
  return { if (missing == null) go() else asking = true }
}

/** Setting up the server, or signing in to one, as a destination of its own: where [rememberFeature] sends people. [onClose] when done or given up. */
@Composable
fun SetUpPage(onboarding: Onboarding, onClose: () -> Unit) {
  val sync = CloudSync.shared
  var closed by remember { mutableStateOf(false) }
  fun close() {
    if (closed) return // while it slides away it can still be done
    closed = true
    sync.dismiss()
    onClose()
  }
  // Signed in, OnboardingGate may have asked something in between: there is nothing left to do here.
  val finished = remember { CocoAuth.account.isSignedIn }
  if (finished) {
    LaunchedEffect(Unit) { close() }
    return
  }
  BackHandler(onBack = ::close)
  SetUpServer(onboarding, sync, onBack = ::close, onDone = ::close)
}
