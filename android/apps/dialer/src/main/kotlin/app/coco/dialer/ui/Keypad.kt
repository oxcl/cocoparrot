package app.coco.dialer.ui

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import app.coco.core.ui.CocoTheme

private val KEYS = listOf(
  listOf('1' to "", '2' to "ABC", '3' to "DEF"),
  listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
  listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
  listOf('*' to "", '0' to "+", '#' to ""),
)

/** The twelve keys. A held one can mean something else ([onHold] says whether it did). */
@Composable
fun Keypad(onKey: (Char) -> Unit, modifier: Modifier = Modifier, onHold: (Char) -> Boolean = { false }) {
  val haptic = LocalHapticFeedback.current
  // 1 is at the left, whatever way the phone's language is written.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      KEYS.forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          row.forEach { (key, under) ->
            Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.medium, color = CocoTheme.colors.card) {
              Column(
                Modifier.clip(MaterialTheme.shapes.medium).combinedClickable(
                  role = Role.Button,
                  onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (!onHold(key)) onKey(key)
                  },
                  onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                    onKey(key)
                  },
                ).heightIn(min = 52.dp).semantics(mergeDescendants = true) { contentDescription = keyName(key) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
              ) {
                Text(key.toString(), style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 28.sp))
                if (under.isNotEmpty()) Text(under, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      }
    }
  }
}

private fun keyName(key: Char) = when (key) {
  '*' -> "Star"
  '#' -> "Hash"
  else -> key.toString()
}

/** The short tone of a key, when the phone is set to make them and isn't silent. */
@Composable
fun rememberKeyTones(): (Char) -> Unit {
  val context = LocalContext.current
  val tones = remember { runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 60) }.getOrNull() }
  DisposableEffect(Unit) { onDispose { tones?.release() } }
  return remember(tones) {
    { key ->
      val wanted = android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.DTMF_TONE_WHEN_DIALING, 1) != 0
      val audible = context.getSystemService(AudioManager::class.java)?.ringerMode == AudioManager.RINGER_MODE_NORMAL
      if (wanted && audible) tones?.startTone(
        when (key) {
          '*' -> ToneGenerator.TONE_DTMF_S
          '#' -> ToneGenerator.TONE_DTMF_P
          else -> ToneGenerator.TONE_DTMF_0 + (key - '0')
        },
        120,
      )
    }
  }
}
