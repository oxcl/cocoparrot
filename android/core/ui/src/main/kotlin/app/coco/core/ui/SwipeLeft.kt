package app.coco.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What swiping a row to the left does. [leaves]: the row goes out of the list with it, otherwise it comes back. */
@Immutable
data class SwipeAction(val label: String, val icon: ImageVector, val danger: Boolean = false, val leaves: Boolean = true, val onSwipe: () -> Unit)

/**
 * A row that does [action] when it is swiped to the left, which it says behind itself. A swipe to the right stays the tabs'
 * ([TabbedHome]), and without an [action] so does one to the left.
 */
@Composable
fun SwipeLeft(action: SwipeAction?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  if (action == null) return Box(modifier) { content() }
  val latest by rememberUpdatedState(action)
  val scope = rememberCoroutineScope()
  val at = remember { Animatable(0f) }
  val touch = LocalHapticFeedback.current
  val scheme = MaterialTheme.colorScheme
  val (fill, ink) = if (action.danger) scheme.errorContainer to scheme.onErrorContainer else scheme.primaryContainer to scheme.onPrimaryContainer
  Box(modifier.semantics { customActions = listOf(CustomAccessibilityAction(action.label) { latest.onSwipe(); true }) }) {
    if (at.value < 0f) Box(Modifier.matchParentSize().clip(MaterialTheme.shapes.small).background(fill), contentAlignment = AbsoluteAlignment.CenterRight) {
      Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(action.label, color = ink, style = MaterialTheme.typography.labelLarge)
        Icon(action.icon, null, tint = ink)
      }
    }
    Box(
      Modifier.offset { IntOffset(at.value.roundToInt(), 0) }.then(if (at.value < 0f) Modifier.background(scheme.background) else Modifier).pointerInput(Unit) {
        val enough = size.width * 0.35f
        val fast = 900.dp.toPx()
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          var x = 0f
          // To the right it isn't taken, and goes on to the tabs around it.
          val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over -> if (over < 0) { change.consume(); x = over } } ?: return@awaitEachGesture
          val speed = VelocityTracker()
          var ready = false
          scope.launch { at.snapTo(x) }
          val ended = horizontalDrag(start.id) { change ->
            speed.addPosition(change.uptimeMillis, change.position)
            x = (x + change.position.x - change.previousPosition.x).coerceIn(-size.width.toFloat(), 0f)
            change.consume()
            if (ready != x <= -enough) {
              ready = !ready
              if (ready) touch.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            }
            scope.launch { at.snapTo(x) }
          }
          val v = speed.calculateVelocity().x
          val done = ended && (ready && v < fast || v < -fast)
          scope.launch {
            if (!done) return@launch run { at.animateTo(0f) }
            if (latest.leaves) at.animateTo(-size.width.toFloat())
            latest.onSwipe()
            if (latest.leaves) delay(1_000) // gone by then; when it stays after all, it is there again
            at.animateTo(0f)
          }
        }
      },
    ) { content() }
  }
}
