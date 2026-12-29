package app.coco.core.onboarding

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AuthUser
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudScreen
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.Gain
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoPush
import app.coco.core.ui.NotificationSetupScreen

/** One thing the app is for: a [picture] that moves in when its page comes up ([SlidePicture], or the app's own), a [title] and a sentence. */
class Slide(val title: String, val text: String, val picture: @Composable (shown: Boolean) -> Unit)

/**
 * Something Android lets only the person allow. [names] are what Android asks about; one that Android has a page of its
 * own for has [page] instead. Without a [required] one the app has nothing to do. One that isn't [needed] yet, such as
 * notifications before there is a server to send them, is asked for once it is.
 */
class AppPermission(
  val icon: ImageVector,
  val title: String,
  val why: String,
  val names: List<String> = emptyList(),
  val required: Boolean = false,
  val page: ((Context) -> Intent)? = null,
  val needed: () -> Boolean = { true },
  val granted: (Context) -> Boolean = { c -> names.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } },
)

/** A step only this app has, such as becoming the phone's app for SMS. It is left out when it isn't [needed]. */
class OwnStep(val id: String, val needed: (Context) -> Boolean, val content: @Composable (onNext: () -> Unit) -> Unit)

/**
 * The first start of an app, the same in all of them: what it is for, what it needs from the phone, then what is optional,
 * Coco Cloud and how notifications arrive.
 *
 * [syncs] is what a server would keep ("your birthdays"), null for an app without one; [gains] what the person gets by it, in the
 * app's own words; [afterSignIn] the app's own part of
 * signing in. [ai] is what AI does in this app ("translates messages"), null when it does nothing; it is set in Coco Cloud.
 * [serverNote] is for an app whose server is more than sync: what to know before setting one up.
 * [files] is what a server that keeps files is for besides ("your documents"), with what that costs: turned on afterwards, by
 * those who want it. Null when the app has none, or its server always keeps them.
 * [notifications] says what they are about in this app, null when none come from a server.
 */
class Onboarding(
  val appName: String,
  val slides: List<Slide>,
  val permissions: List<AppPermission> = emptyList(),
  val own: List<OwnStep> = emptyList(),
  val syncs: String? = null,
  gains: List<Gain>? = null,
  val serverNote: String? = null,
  val afterSignIn: suspend (AuthUser) -> Unit = {},
  val ai: String? = null,
  val files: String? = null,
  val notifications: String? = null,
) {
  val gains: List<Gain> = gains ?: listOfNotNull(
    syncs?.let { Gain(Icons.Outlined.Devices, "On all your devices", "${it.replaceFirstChar(Char::uppercase)} on your other phones and in the browser") },
    Gain(Icons.Outlined.CloudDone, "Never lost", "A lost or new phone loses nothing"),
    ai?.let { Gain(Icons.Outlined.AutoAwesome, "With AI", "It $it") },
  )
}

/** The transport of core:push-unified. */
private const val COCO = "unified"

internal const val SLIDES = "slides"
internal const val PERMISSIONS = "permissions"
internal const val CLOUD_STEP = "cloud"
internal const val NOTIFICATIONS = "notifications"

/** The steps in their order. [open] says whether one still has something to ask. */
internal fun Onboarding.stepsAfter(step: String?, open: (String) -> Boolean): String? {
  val all = listOf(SLIDES) + own.map { it.id } + listOf(PERMISSIONS, CLOUD_STEP, NOTIFICATIONS)
  return all.drop(all.indexOf(step) + 1).firstOrNull(open)
}

/**
 * The app itself, behind its first start. Later it still asks once how notifications should arrive, when Coco Cloud is turned on in
 * Settings and nobody has said so yet; and once for each optional permission that came with an update ([AskAccess]). Without a
 * required one the app waits behind the page of the first start. For what is declined and needed after all: [rememberAccess].
 */
@Composable
fun OnboardingGate(onboarding: Onboarding, content: @Composable () -> Unit) = ServerRefusalGate(onboarding.appName) { Gate(onboarding, content) }

@Composable
private fun Gate(onboarding: Onboarding, content: @Composable () -> Unit) {
  val context = LocalContext.current
  val store = remember { OnboardingStore(context) }
  var done by remember { mutableStateOf(store.done) }
  CocoAuth.account.state.collectAsStateWithLifecycle().value // follows sign-ins: the steps are looked at again
  val choice by CocoPush.choice.collectAsStateWithLifecycle()
  val asksNotifications = onboarding.notifications != null && choice == null && CocoAuth.account.isSignedIn

  var visits by remember { mutableIntStateOf(0) } // back from Android's settings: look again
  LifecycleResumeEffect(Unit) {
    visits++
    onPauseOrDispose {}
  }
  // The app comes back where it was: signing in brings a question in its place.
  val place = rememberSaveableStateHolder()
  val stuck = remember(visits) { onboarding.permissions.filter { it.required && it.needed() && !it.granted(context) } }

  if (!done) {
    Steps(onboarding) {
      // Those that were allowed all along had no page to be asked on.
      store.asked += onboarding.permissions.filter { it.needed() && it.granted(context) }.map { it.id }
      store.done = true
      done = true
      visits++
    }
  } else if (stuck.isNotEmpty()) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { PermissionsPage(stuck, onDone = { visits++ }) }
  } else if (asksNotifications) {
    NotificationsStep(onboarding.notifications!!, onDone = {})
  } else {
    place.SaveableStateProvider("app", content)
    // One at a start, so that an update doesn't begin with a row of questions. Signing in may need another.
    var new by remember(CocoAuth.account.isSignedIn, choice) { mutableStateOf(onboarding.permissions.firstOrNull { it.needed() && it.id !in store.asked && !it.granted(context) }) }
    new?.let { AskAccess(it) { _ -> store.asked += it.id; new = null } }
  }
}

@Composable
private fun Steps(onboarding: Onboarding, onDone: () -> Unit) {
  val context = LocalContext.current
  val account = CocoAuth.account
  val store = remember { OnboardingStore(context) }
  val sync = CloudSync.sharedOrNull.takeIf { onboarding.syncs != null }

  fun open(step: String): Boolean = when (step) {
    SLIDES -> onboarding.slides.isNotEmpty()
    PERMISSIONS -> onboarding.permissions.any { it.needed() && !it.granted(context) }
    CLOUD_STEP -> sync != null && !account.isSignedIn
    NOTIFICATIONS -> onboarding.notifications != null && account.isSignedIn && CocoPush.choice.value == null
    else -> onboarding.own.first { it.id == step }.needed(context)
  }

  var step by rememberSaveable { mutableStateOf(onboarding.stepsAfter(null, ::open)) }
  // What was gone through, for the way back.
  var past by rememberSaveable { mutableStateOf(emptyList<String>()) }
  var slide by rememberSaveable { mutableIntStateOf(0) }
  val next: () -> Unit = {
    past = past + listOfNotNull(step)
    step = onboarding.stepsAfter(step, ::open)
  }
  // Settled for good, such as being signed in, there is nothing to go back to. What was allowed shows as allowed.
  val before = past.lastOrNull { it == SLIDES || it == PERMISSIONS || open(it) }
  val now = step
  if (now == null) {
    LaunchedEffect(Unit) { onDone() }
    return
  }
  // The pages have their own ways back within them, which come first.
  BackHandler(before != null) {
    sync?.dismiss()
    past = past.take(past.lastIndexOf(before))
    step = before
  }
  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    when (now) {
      SLIDES -> SlidesPage(onboarding.slides, slide) { slide = it; next() }
      PERMISSIONS -> {
        val asked = remember { onboarding.permissions.filter { it.needed() } }
        PermissionsPage(asked, onDone = { store.asked += asked.map { it.id }; next() })
      }
      // Everything works without it, so it can wait.
      CLOUD_STEP -> CloudOf(onboarding, sync!!, onBack = null, onDone = next, onSkip = { sync.dismiss(); next() })
      NOTIFICATIONS -> NotificationsStep(onboarding.notifications!!, onDone = next)
      else -> onboarding.own.first { it.id == now }.content(next)
    }
  }
}

/** How notifications arrive. Nothing is asked when Coco Cloud receives already: then it does so for this app too. */
@Composable
internal fun NotificationsStep(text: String, onDone: () -> Unit, receives: suspend (Context) -> Boolean = ::cloudReceives) {
  val context = LocalContext.current
  var ask by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (ask) return@LaunchedEffect
    if (CocoPush.options(context).any { it.transport.id == COCO && it.isAvailable } && receives(context)) {
      CocoPush.choose(context, COCO)
      onDone()
    } else ask = true
  }
  if (ask) NotificationSetupScreen(text, onDone) else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
}

/** Having signed this app in, Coco Cloud is on the server itself. */
private suspend fun cloudReceives(context: Context) = CloudSync.sharedOrNull?.state?.value?.access != null || CocoCloud(context).receives()

/** [CloudScreen] in the words of this app. */
@Composable
internal fun CloudOf(onboarding: Onboarding, sync: CloudSync, onBack: (() -> Unit)?, onDone: () -> Unit, onSkip: (() -> Unit)? = null, getCloud: Boolean = false) = CloudScreen(
  CocoAuth.account, onboarding.appName, onboarding.gains, sync, onDone, onBack, onSkip, onboarding.afterSignIn, onboarding.serverNote, getCloud,
)

/** Whether this app was started before. An app that was updated to its first version with this page has been. */
internal class OnboardingStore(context: Context) {
  private val kv = SharedPreferencesStore(context, "coco_onboarding")
  private val updated = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).run { lastUpdateTime > firstInstallTime } }.getOrDefault(false)
  private val new = kv.getString(KEY) == null

  init {
    // Said once, at the very first start: an update in the middle of the steps doesn't end them.
    if (new) kv.putString(KEY, if (updated) DONE else "started")
  }

  var done: Boolean
    get() = kv.getString(KEY) == DONE
    set(value) = kv.putString(KEY, if (value) DONE else "started")

  /** The permissions ([AppPermission.id]) the person was asked for. What they declined isn't asked again without a reason. */
  var asked: Set<String>
    get() = kv.getString(ASKED)?.split('\n').orEmpty().toSet()
    set(value) = kv.putString(ASKED, value.joinToString("\n"))

  private companion object {
    const val ASKED = "asked"
    const val KEY = "state"
    const val DONE = "done"
  }
}
