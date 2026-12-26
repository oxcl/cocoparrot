package app.coco.core.onboarding

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.PhoneApps
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.TakeOver
import app.coco.core.push.CocoPush
import app.coco.core.ui.BrandName
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/** A page of the first start: the app's name, what is asked, and the buttons within the thumb's reach. */
@Composable
private fun Page(buttons: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Column(
      Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      BrandName(Modifier.padding(bottom = 8.dp))
      content()
    }
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, content = buttons)
  }
}

@Composable
internal fun SlidesPage(slides: List<Slide>, onDone: () -> Unit) {
  val pager = rememberPagerState { slides.size }
  val scope = rememberCoroutineScope()
  val last = pager.currentPage == slides.lastIndex
  BackHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
  Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      BrandName(Modifier.weight(1f))
      if (!last) TextButton(onDone) { Text("Skip") }
    }
    HorizontalPager(pager, Modifier.weight(1f)) { page ->
      val slide = slides[page]
      BoxWithConstraints {
        // Centred, and with a large font it scrolls.
        Column(
          Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 32.dp, vertical = 16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(min = 280.dp), contentAlignment = Alignment.Center) { slide.picture(pager.settledPage == page) }
          Text(slide.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
          Text(slide.text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 420.dp))
        }
      }
    }
    if (slides.size > 1) {
      Row(
        Modifier.padding(vertical = 12.dp).semantics { contentDescription = "Page ${pager.currentPage + 1} of ${slides.size}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        slides.indices.forEach { i ->
          val on = i == pager.currentPage
          val width by animateDpAsState(if (on) 22.dp else 7.dp, label = "dot")
          Box(Modifier.width(width).height(7.dp).background(if (on) CocoTheme.colors.fill else CocoTheme.colors.divider, CircleShape))
        }
      }
    }
    PrimaryButton(
      { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
      Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
    ) { Text(if (last) "Get started" else "Next") }
  }
}

/** A large [icon] that lands with a small bounce, and smaller ones ([around]) that come out from behind it and float. */
@Composable
fun SlidePicture(icon: ImageVector, around: List<ImageVector>, shown: Boolean) {
  val still = remember { !ValueAnimator.areAnimatorsEnabled() }
  val here by animateFloatAsState(if (shown || still) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow), label = "landing")
  val floating = rememberInfiniteTransition(label = "floating")
  val drift by floating.animateFloat(0f, 1f, infiniteRepeatable(tween(2_600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "drift")
  Box(Modifier.size(280.dp), contentAlignment = Alignment.Center) {
    around.forEachIndexed { i, small ->
      val angle = Math.toRadians(-60.0 + i * 360.0 / around.size)
      Box(
        Modifier.graphicsLayer {
          val far = 112.dp.toPx() * here
          translationX = (cos(angle) * far).toFloat()
          translationY = (sin(angle) * far).toFloat() + if (still) 0f else (if (i % 2 == 0) drift else 1 - drift) * 10.dp.toPx()
          alpha = here.coerceIn(0f, 1f)
        }.size(58.dp).background(CocoTheme.colors.quiet, CircleShape),
        contentAlignment = Alignment.Center,
      ) { Icon(small, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Box(
      Modifier.graphicsLayer { val s = 0.6f + 0.4f * here; scaleX = s; scaleY = s; alpha = here.coerceIn(0f, 1f) }
        .size(132.dp).background(CocoTheme.colors.fill, CircleShape),
      contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(60.dp), tint = CocoTheme.colors.onFill) }
  }
}

@Composable
internal fun PermissionsPage(permissions: List<AppPermission>, onDone: () -> Unit) {
  val context = LocalContext.current
  var visits by remember { mutableIntStateOf(0) } // back from Android's settings: look again
  LifecycleResumeEffect(Unit) {
    visits++
    onPauseOrDispose {}
  }
  val granted = remember(visits) { permissions.map { it.granted(context) } }
  var asked by rememberSaveable { mutableStateOf(false) }
  val names = permissions.filterIndexed { i, _ -> !granted[i] }.flatMap { it.names }
  val stuck = permissions.filterIndexed { i, p -> p.required && !granted[i] }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    asked = true
    visits++
    if (permissions.none { it.required && !it.granted(context) } && permissions.none { it.page != null && !it.granted(context) }) onDone()
  }

  // For a result, as the question for a role (the phone app, the SMS app) works only so.
  val page = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { visits++ }

  Page(buttons = {
    val asks = names.isNotEmpty() && !asked
    PrimaryButton({ if (asks) ask.launch(names.toTypedArray()) else onDone() }, Modifier.fillMaxWidth(), enabled = asks || stuck.isEmpty()) { Text("Continue") }
  }) {
    Text("What it needs from your phone", style = MaterialTheme.typography.headlineSmall)
    Text(if (names.isNotEmpty() && !asked) "Android asks you about each of them next." else "You can change this in Android's settings at any time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    permissions.forEachIndexed { i, p ->
      PaddedCard {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          Icon(p.icon, null, Modifier.padding(top = 2.dp).size(22.dp))
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (p.required) p.title else "${p.title} (optional)", style = MaterialTheme.typography.bodyLarge)
            Text(p.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          if (granted[i]) Icon(Icons.Outlined.CheckCircle, "Allowed", tint = MaterialTheme.colorScheme.primary)
        }
        if (!granted[i] && p.page != null) SecondaryButton({ page.launch(p.page.invoke(context)) }) { Text("Allow") }
      }
    }
    // Android asks only twice; from then on its settings are the only way.
    if (asked && stuck.isNotEmpty()) {
      SettingsNote("Without ${stuck.joinToString(" and ") { it.inSentence }} the app can't work.", error = true)
      SecondaryButton({ context.startActivity(appSettings(context)) }) { Text("Open Android's settings") }
    }
  }
}

/** Whether to sync at all; how is on the next page (SyncScreen). */
@Composable
internal fun SyncPage(onboarding: Onboarding, onWanted: () -> Unit, onSkip: () -> Unit) {
  val needed = onboarding.needsServer
  Page(buttons = {
    PrimaryButton(onWanted, Modifier.fillMaxWidth()) { Text("Set up with Cloudflare") }
    TextButton(onSkip) { Text("Not now") }
  }) {
    Text(if (needed != null) "${onboarding.appName} needs a server" else "Also on your other phones?", style = MaterialTheme.typography.headlineSmall)
    Text(needed ?: "Everything works on this phone alone. With sync you also have ${onboarding.syncs} on your other phones and in the browser.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    PaddedCard {
      Settled(Icons.Outlined.CloudSync, "A server of your own", "The app sets it up on your Cloudflare account." + if (needed == null) " A free one is enough." else "")
      Settled(Icons.Outlined.Lock, "Yours alone", "The makers of this app can't see what is on it.")
      if (needed == null) Settled(Icons.Outlined.Settings, "Any time", "You can turn it on or off in Settings.")
    }
  }
}

/** What another Coco app was told, to be used here too with one tap. */
@Composable
internal fun TakeOverPage(from: PhoneSettings, onboarding: Onboarding, sync: CloudSync, onDone: () -> Unit, onOwn: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val state by sync.state.collectAsStateWithLifecycle()
  val account = CocoAuth.account
  var working by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  val transport = CocoPush.transport(from.notifications).takeIf { onboarding.notifications != null }

  fun finish() {
    if (transport != null && CocoPush.options(context).any { it.transport.id == transport.id && it.isAvailable }) CocoPush.choose(context, transport.id)
    onDone()
  }
  val signedIn = account.state.collectAsStateWithLifecycle().value.let { account.isSignedIn }
  LaunchedEffect(signedIn, state.busy, working) { if (signedIn && !state.busy && !working) finish() }

  // Agreed to in the other app already, unless that one has nothing to do with this server.
  state.byHand?.takeIf { !state.busy }?.let { on ->
    return Page(buttons = {}) { TakeOver(on, state.error, sync::takeOver, sync::dismiss) }
  }

  Page(buttons = {
    val busy = working || state.busy
    PrimaryButton({
      error = null
      val phone = from.account
      if (from.cloud != null) sync.connect(from.cloud, onboarding.afterSignIn)
      else if (phone != null) scope.launch {
        working = true
        try {
          onboarding.afterSignIn(account.signInWithCode(PhoneApps(context).code(phone, account.app)))
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          error = e.message ?: "That didn't work."
        } finally {
          working = false
        }
      }
    }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Use these here too") }
    TextButton({ sync.dismiss(); onOwn() }, enabled = !busy) { Text("Choose something else") }
  }) {
    Text("As in ${from.appName}?", style = MaterialTheme.typography.headlineSmall)
    Text("You have set this up on this phone already.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    PaddedCard {
      Settled(Icons.Outlined.CloudSync, "Sync ${onboarding.syncs}", from.cloud?.let { "With your Cloudflare account ${it.accountName}" } ?: "Signed in as ${from.account?.username}")
      if (transport != null) Settled(Icons.Outlined.Notifications, "Notifications", transport.title)
    }
    if (working || state.busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
      Text(state.step ?: "Signing in")
    }
    (error ?: state.error)?.let { SettingsNote(it, error = true) }
  }
}

@Composable
private fun Settled(icon: ImageVector, title: String, text: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    Icon(icon, null, Modifier.padding(top = 2.dp).size(22.dp))
    Column {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}
