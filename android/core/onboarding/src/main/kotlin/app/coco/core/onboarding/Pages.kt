package app.coco.core.onboarding

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.coco.core.ui.BrandName
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SettingsNote
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch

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
internal fun SlidesPage(slides: List<Slide>, start: Int, onDone: (at: Int) -> Unit) {
  val pager = rememberPagerState(start) { slides.size }
  val scope = rememberCoroutineScope()
  val last = pager.currentPage == slides.lastIndex
  BackHandler(pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
  Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      BrandName(Modifier.weight(1f))
      if (!last) TextButton({ onDone(pager.currentPage) }) { Text("Skip") }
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
          Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(min = 280.dp).padding(bottom = 10.dp), contentAlignment = Alignment.Center) { slide.picture(pager.settledPage == page) }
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
      { if (last) onDone(pager.currentPage) else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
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
  val stuck = permissions.filterIndexed { i, p -> p.required && !granted[i] }

  Page(buttons = {
    PrimaryButton(onDone, Modifier.fillMaxWidth(), enabled = stuck.isEmpty()) { Text("Continue") }
  }) {
    Text("What it needs from your phone", style = MaterialTheme.typography.headlineSmall)
    Text(
      when {
        granted.all { it } -> "All set. You can change this in Android's settings at any time."
        stuck.isEmpty() -> "Touch what you want to allow."
        else -> "Touch each to allow it. Without ${stuck.joinToString(" and ") { it.inSentence }} the app can't work."
      },
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    permissions.forEachIndexed { i, p -> key(p.id) { PermissionCard(p, granted[i]) { visits++ } } }
  }
}

/** Touched, it brings Android's question for [p]; once allowed it says so. */
@Composable
private fun PermissionCard(p: AppPermission, granted: Boolean, onAnswer: () -> Unit) {
  val question = rememberQuestion(p) { onAnswer() }
  CocoCard(onClick = question.ask.takeIf { !granted }, accent = granted) {
    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      Icon(p.icon, null, Modifier.padding(top = 2.dp).size(22.dp))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(if (p.required) p.title else "${p.title} (optional)", style = MaterialTheme.typography.bodyLarge)
        Text(p.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (question.silent && !granted) SettingsNote("Android doesn't ask for this any more. Allow it in its settings.")
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (granted) Icon(Icons.Outlined.CheckCircle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
          Text(if (granted) "Allowed" else if (question.silent) "Open settings" else "Allow", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
      }
    }
  }
}

/**
 * A look at the app on a slide: its own components with invented content, a little smaller than life, in the frame of a phone or, with
 * an [address], of a browser. It comes in when its page does. Nothing in it can be touched; a screen reader hears the slide's words.
 */
@Composable
fun SlidePreview(shown: Boolean, modifier: Modifier = Modifier, address: String? = null, content: @Composable ColumnScope.() -> Unit) {
  val still = remember { !ValueAnimator.areAnimatorsEnabled() }
  val here by animateFloatAsState(if (shown || still) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessLow), label = "preview")
  val density = LocalDensity.current
  // A picture: it keeps its proportions, whatever size of text the phone is set to.
  CompositionLocalProvider(LocalDensity provides Density(density.density * 0.84f, 1f)) {
    Box(
      modifier.graphicsLayer {
        val s = 0.92f + 0.08f * here
        scaleX = s; scaleY = s; alpha = 0.2f + 0.8f * here.coerceIn(0f, 1f); translationY = (1 - here) * 24.dp.toPx()
      }.clearAndSetSemantics {},
    ) {
      Surface(Modifier.fillMaxWidth(), RoundedCornerShape(if (address == null) 28.dp else 16.dp), MaterialTheme.colorScheme.background, border = BorderStroke(2.dp, CocoTheme.colors.divider), shadowElevation = 6.dp) {
        Column {
          if (address != null) Row(Modifier.fillMaxWidth().background(CocoTheme.colors.quiet).padding(horizontal = 14.dp, vertical = 9.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            repeat(3) { Box(Modifier.size(9.dp).background(CocoTheme.colors.divider, CircleShape)) }
            Text(address, Modifier.padding(start = 8.dp).weight(1f).background(MaterialTheme.colorScheme.background, CircleShape).padding(horizontal = 12.dp, vertical = 3.dp), style = MaterialTheme.typography.bodySmall)
          }
          content()
        }
      }
      Box(Modifier.matchParentSize().pointerInput(Unit) {}) // over it, so that nothing below is touched
    }
  }
}
