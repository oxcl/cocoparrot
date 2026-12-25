package app.coco.core.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import app.coco.core.common.copyToClipboard

/** Copies a text, with the small buzz of a long press: for the `onLongClick` of something that can also be tapped. */
@Composable
fun rememberCopy(): (String) -> Unit {
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  return { haptics.performHapticFeedback(HapticFeedbackType.LongPress); copyToClipboard(context, it) }
}

/** Touching and holding this copies [text] (an address, a number). For what can't be tapped; see [rememberCopy]. */
@Composable
fun Modifier.copyOnHold(text: String): Modifier {
  val copy = rememberCopy()
  return pointerInput(text) { detectTapGestures(onLongPress = { copy(text) }) }
    .semantics { onLongClick("Copy $text") { copy(text); true } }
}
