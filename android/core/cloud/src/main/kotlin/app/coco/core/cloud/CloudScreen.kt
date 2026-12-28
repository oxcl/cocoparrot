package app.coco.core.cloud

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.ToggleOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAccount
import app.coco.core.auth.CocoAccountRow
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.common.CocoApps
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.IconLine
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.Tone
import app.coco.core.ui.Tones
import app.coco.core.ui.colors
import java.io.IOException
import kotlinx.coroutines.launch

/** Something an app can do with Coco Cloud: a [title] of a few words, and what that means in one short sentence. */
class Gain(val icon: ImageVector, val title: String, val text: String)

/** "Coco Cloud" in an app's settings, in place of [CocoAccountRow] while nobody is signed in. */
@Composable
fun CloudRow(account: CocoAccount, onOpen: () -> Unit) {
  val state by account.state.collectAsStateWithLifecycle()
  val ended = when (val s = state) {
    is AccountState.SignedIn -> return CocoAccountRow(account, onOpen)
    is AccountState.SignedOut -> s.ended
  }
  PaddedCard(onClick = onOpen) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Column(Modifier.weight(1f)) {
        Text(CLOUD, style = MaterialTheme.typography.bodyLarge)
        SettingsNote(if (ended != null) "Stopped: ${ended.user.username} was signed out. Everything is still on this phone." else "Off. Does more, on a server you own.")
      }
      Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** What the person's own server, and what an app does with it, is called. */
const val CLOUD = "Coco Cloud"

/**
 * Coco Cloud: what the app gains by it ([gains]), and turning it on, all on one page. With the app Coco Cloud signed in on this phone that is one
 * touch, "Continue as …"; without Coco Cloud a sheet says what it is for ([GetCloudSheet]; [getCloud]: at once). Or one signs in to a server one
 * has. [onDone] is called once signed in; [afterSignIn] is the app's own part of signing in. [onSkip] where it is offered, not asked
 * for. [note]: what to know before setting up this app's server.
 */
@Composable
fun CloudScreen(
  account: CocoAccount,
  appName: String,
  gains: List<Gain>,
  sync: CloudSync,
  onDone: () -> Unit,
  onBack: (() -> Unit)?,
  onSkip: (() -> Unit)? = null,
  afterSignIn: suspend (AuthUser) -> Unit = {},
  note: String? = null,
  getCloud: Boolean = false,
) {
  val state by sync.state.collectAsStateWithLifecycle()
  val signedIn by account.state.collectAsStateWithLifecycle()
  var haveOne by rememberSaveable { mutableStateOf(false) }
  val coco = rememberCoco { sync.connect(it, afterSignIn) }
  BackHandler(haveOne) { haveOne = false }
  // Signed in, OnboardingGate may have asked something in place of this screen: there is nothing left to do here.
  val finished = remember { haveOne && account.isSignedIn }
  if (finished) return LaunchedEffect(Unit) { onDone() }
  if (haveOne) return CocoSignInScreen(account, appName, onSignedIn = { onDone() }, onBack = { haveOne = false }, afterSignIn = afterSignIn)
  // Somebody signed in is here to let the app look after the server they have.
  LaunchedEffect(signedIn, state.busy, state.access) { if (signedIn is AccountState.SignedIn && !state.busy && state.access != null) onDone() }

  val byHand = state.byHand
  if (state.busy || byHand != null) return FormScaffold(CLOUD, onBack) {
    if (byHand == null || state.busy) Working(state.step!!) else TakeOver(byHand, state.error, sync::takeOver, sync::dismiss)
  }
  var getSheet by rememberSaveable { mutableStateOf(getCloud && !coco.isHere) }
  if (getSheet && !coco.isHere) GetCloudSheet { getSheet = false }
  FormScaffold(CLOUD, onBack, bottomBar = {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      (state.error ?: coco.error)?.let { SettingsNote(it, error = true, modifier = Modifier.padding(bottom = 8.dp)) }
      PrimaryButton(if (coco.isHere) coco.ask else ({ getSheet = true }), Modifier.fillMaxWidth()) { Text(coco.name?.let { "Continue as $it" } ?: "Turn on $CLOUD", textAlign = TextAlign.Center) }
      if (coco.name != null) SettingsNote("That is who you are in Coco Cloud on this phone.", modifier = Modifier.padding(top = 6.dp))
      if (signedIn !is AccountState.SignedIn) TextButton({ sync.dismiss(); haveOne = true }) { Text("I have a server already") }
      if (onSkip != null) TextButton(onSkip) { Text("Not now") }
    }
  }) {
    (signedIn as? AccountState.SignedOut)?.ended?.let { NoticeCard("${it.user.username} was signed out", text = "Everything is still on this phone.", icon = Icons.Outlined.CloudOff) }
    Text("$appName can do more", style = MaterialTheme.typography.headlineSmall)
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) { gains.forEachIndexed { i, g -> GainRow(g, Tones.all[i % Tones.all.size]) } }
    PaddedCard {
      IconLine(Icons.Outlined.CloudQueue, "A server you own, free on Cloudflare")
      IconLine(Icons.Outlined.Lock, "Yours alone: we can't see what is on it")
      IconLine(Icons.Outlined.ToggleOn, if (note == null) "On or off at any time, in Settings" else "Any time: it can wait, and is in Settings")
    }
    note?.let { SettingsNote(it) }
  }
}

@Composable
private fun GainRow(gain: Gain, tone: Tone) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
  val (fill, ink) = tone.colors()
  Box(Modifier.size(46.dp).background(fill, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) { Icon(gain.icon, null, tint = ink) }
  Column(Modifier.weight(1f)) {
    Text(gain.title, style = MaterialTheme.typography.titleMedium)
    Text(gain.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

private val CLOUD_GAINS = listOf(
  Gain(Icons.Outlined.CloudQueue, "Your cloud", "Sign in once, and it sets up every app"),
  Gain(Icons.Outlined.AutoAwesome, "AI", "Translation, search and voice"),
  Gain(Icons.Outlined.NotificationsActive, "Push", "Notifications arrive at once"),
  Gain(Icons.Outlined.Alarm, "Reminders", "They ring on time"),
)

/** What Coco Cloud is for, over the page that needs it, and the way to get it. Whoever shows it takes it away once Coco Cloud is there. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GetCloudSheet(onDismiss: () -> Unit) {
  val context = LocalContext.current
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(
      Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Box(Modifier.size(72.dp).background(CocoTheme.colors.fill, RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Cloud, null, Modifier.size(38.dp), tint = CocoTheme.colors.onFill)
      }
      Text("First, get Coco Cloud", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
      Text("One small app that all Coco apps share.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
      CLOUD_GAINS.chunked(2).forEachIndexed { r, two ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          two.forEachIndexed { i, g ->
            val (fill, ink) = Tones.all[(r * 2 + i + 2) % Tones.all.size].colors()
            Column(Modifier.weight(1f).fillMaxHeight().background(fill, CocoTheme.cardShape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Icon(g.icon, null, Modifier.padding(bottom = 4.dp).size(26.dp), tint = ink)
              Text(g.title, style = MaterialTheme.typography.titleMedium, color = ink)
              Text(g.text, style = MaterialTheme.typography.bodySmall, color = ink)
            }
          }
        }
      }
      PrimaryButton({ CocoApps.getCloud(context) }, Modifier.padding(top = 8.dp).fillMaxWidth()) { Text("Install Coco Cloud") }
      SecondaryButton(onDismiss, Modifier.fillMaxWidth()) { Text("Not now") }
    }
  }
}

/** What is being set up right now. */
@Composable
fun Working(step: String, onStop: (() -> Unit)? = null) {
  PaddedCard {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
      Text(step, style = MaterialTheme.typography.bodyLarge)
    }
  }
  if (onStop != null) TextButton(onStop) { Text("Cancel") }
  else SettingsNote("This takes about half a minute. You can leave this page meanwhile.")
}

/** A Coco server that was set up by hand, found on [on]: nothing on it is replaced but the program. */
@Composable
fun TakeOver(on: CloudflareAccount, error: String?, onTakeOver: () -> Unit, onCancel: () -> Unit) {
  Text("You have a Coco server", style = MaterialTheme.typography.titleMedium)
  Text("There is one on your Cloudflare account ${on.name} that was set up by hand. The app can take it over and keep it up to date from now on.", style = MaterialTheme.typography.bodyLarge)
  Text(
    "Everything on it stays: your data, its address, your password and who is signed in. If the update fails, the database is put back as it was.",
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  error?.let { SettingsNote(it, error = true) }
  PrimaryButton(onTakeOver, Modifier.fillMaxWidth()) { Text("Take it over") }
  TextButton(onCancel) { Text("Leave it as it is") }
}

/** Being let in to Cloudflare by Coco on this phone. [name]: whose account that is, once somebody is signed in there. */
class CocoLink internal constructor(val isHere: Boolean, val name: String?, val error: String?, val ask: () -> Unit)

/** [onAccess] is called once Coco lets this app in: at once, or when the person comes back from there. */
@Composable
fun rememberCoco(onAccess: (CloudAccess) -> Unit): CocoLink {
  val context = LocalContext.current
  val cloudApp = remember { CocoCloud(context.applicationContext) }
  val scope = rememberCoroutineScope()
  val now by rememberUpdatedState(onAccess)
  var here by remember { mutableStateOf(cloudApp.isHere()) }
  var there by rememberSaveable { mutableStateOf(false) } // the person was sent to Coco
  var name by remember { mutableStateOf<String?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  LifecycleResumeEffect(Unit) {
    here = cloudApp.isHere()
    scope.launch { name = cloudApp.name() }
    if (there) scope.launch {
      try {
        cloudApp.access()?.let { there = false; now(it) }
      } catch (_: IOException) {
        error = NO_ANSWER
      }
    }
    onPauseOrDispose {}
  }
  return CocoLink(here, name, error) {
    error = null
    scope.launch {
      try {
        val access = cloudApp.ask()
        if (access != null) return@launch now(access)
        there = true
        cloudApp.open(context)
      } catch (_: IOException) {
        error = NO_ANSWER
      }
    }
  }
}

private const val NO_ANSWER = "Coco Cloud didn't answer. Open it once, then try again."

/** [text] when Coco is here, else the way to get it. */
@Composable
fun CocoButton(coco: CocoLink, text: String) {
  var getSheet by rememberSaveable { mutableStateOf(false) }
  if (getSheet && !coco.isHere) GetCloudSheet { getSheet = false }
  PrimaryButton(if (coco.isHere) coco.ask else ({ getSheet = true }), Modifier.fillMaxWidth()) { Text(if (coco.isHere) text else "Install Coco Cloud") }
}

/** For CocoAccountScreen's `ownServer`: null when the app didn't set up the server itself. */
@Composable
fun ownServer(sync: CloudSync?): (@Composable ColumnScope.() -> Unit)? {
  if (sync == null) return null
  val state by sync.state.collectAsStateWithLifecycle()
  val access = state.access ?: return null
  return {
    Text("On your Cloudflare account ${access.accountName}")
    val coco = rememberCoco { sync.connect(it) }
    when {
      state.busy -> SettingsNote("${state.step}…")
      state.locked -> {
        SettingsNote("Coco Cloud doesn't let the app in to Cloudflare, so it can't bring your server up to date. Everything else goes on.")
        coco.error?.let { SettingsNote(it, error = true) }
        CocoButton(coco, "Open Coco Cloud")
      }
      state.outdated -> {
        SettingsNote("Your server is older than this app.")
        PrimaryButton(sync::update) { Text("Update your server") }
      }
      else -> SettingsNote("Up to date with this app.")
    }
    state.error?.let { SettingsNote(it, error = true) }
    SwitchRow("Update by itself", access.updatesItself, { sync.setUpdatesItself(it) })
  }
}
