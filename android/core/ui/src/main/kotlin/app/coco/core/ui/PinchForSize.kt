package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * Two fingers on [content] make its text larger or smaller. [size] is what it is now, 1 as the phone has it; [onSize] gets each new one
 * within [range] and [onDone] comes once the fingers are gone. The size is said while they are there.
 */
@Composable
fun PinchForSize(
  size: Float,
  range: ClosedFloatingPointRange<Float>,
  onSize: (Float) -> Unit,
  onDone: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit,
) {
  val current by rememberUpdatedState(size)
  val tell by rememberUpdatedState(onSize)
  val done by rememberUpdatedState(onDone)
  var pinching by remember { mutableStateOf(false) }
  Box(
    modifier.pointerInput(range) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var now: Float? = null
        do {
          // Before a list, which would scroll with the first finger.
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (event.changes.count { it.pressed } >= 2) {
            now = ((now ?: current) * event.calculateZoom()).coerceIn(range)
            pinching = true
            tell(now)
          }
          // The finger that stays longer scrolls nothing either.
          if (now != null) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
        pinching = false
        if (now != null) done()
      }
    },
  ) {
    content()
    if (pinching) Text(
      "${Math.round(size * 100)}%",
      Modifier.align(Alignment.Center).background(CocoTheme.colors.fill, MaterialTheme.shapes.large).padding(horizontal = 18.dp, vertical = 10.dp),
      color = CocoTheme.colors.onFill, style = MaterialTheme.typography.titleMedium,
    )
  }
}
