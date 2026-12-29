package app.coco.dialer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.coco.core.ui.CocoTheme
import app.coco.dialer.data.numberIn

private val KEYS = listOf(
  listOf('1' to "", '2' to "ABC", '3' to "DEF"),
  listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
  listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
  listOf('*' to "", '0' to "+", '#' to ""),
)

/** The twelve keys, as one surface without lines or boxes: it lies on a panel with what belongs to it. A held one can mean something else ([onHold] says whether it did). [low] leaves room for more above them. */
@Composable
fun Keypad(onKey: (Char) -> Unit, modifier: Modifier = Modifier, low: Boolean = false, onHold: (Char) -> Boolean = { false }) {
  val haptic = LocalHapticFeedback.current
  // Nearly square where the screen is tall enough, lower on a small or lying one.
  val height = (LocalConfiguration.current.screenHeightDp * 0.082f).coerceIn(54f, if (low) 66f else 76f).dp
  // 1 is at the left, whatever way the phone's language is written.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 312.dp)) {
      KEYS.forEach { row ->
        Row {
          row.forEach { (key, under) ->
            Column(
              Modifier.weight(1f).clip(MaterialTheme.shapes.large).combinedClickable(
                role = Role.Button,
                onLongClick = {
                  haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                  if (!onHold(key)) onKey(key)
                },
                onClick = {
                  haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                  onKey(key)
                },
              ).heightIn(min = height).semantics(mergeDescendants = true) { contentDescription = keyName(key) },
              horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
              Text(key.toString(), style = MaterialTheme.typography.titleLarge.copy(fontSize = 32.sp, lineHeight = 36.sp, fontWeight = FontWeight.Normal))
              if (under.isNotEmpty()) Text(under, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
          }
        }
      }
    }
  }
}

/**
 * The bar above the keys with what was typed; it keeps its place, with a [hint], when that is nothing. With [onPaste] a number can be
 * pasted: by the button while the bar is empty, and by touching or holding the bar, which also copies. [onFold] is for keys that can be
 * folded away and are [open] or not.
 */
@Composable
fun TypedBar(
  typed: String, hint: String, onDelete: (() -> Unit)? = null, onClear: () -> Unit = {}, onPaste: (() -> Unit)? = null,
  open: Boolean = true, onFold: ((Boolean) -> Unit)? = null,
) {
  val context = LocalContext.current
  val haptic = LocalHapticFeedback.current
  var menu by remember { mutableStateOf(false) }
  Surface(Modifier.fillMaxWidth().padding(bottom = 6.dp), shape = CircleShape, color = CocoTheme.colors.quiet, contentColor = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
      // As wide at the left as the button at the right, so that the number is in the middle.
      if (onFold != null) IconButton({ onFold(!open) }) { Icon(if (open) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.Dialpad, if (open) "Hide the keys" else "Show the keys") }
      else if (onPaste != null) Spacer(Modifier.width(48.dp))
      Box(
        Modifier.weight(1f).then(
          if (onPaste == null) Modifier else Modifier.combinedClickable(
            onLongClickLabel = "Copy or paste",
            onLongClick = {
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              menu = true
            },
            onClick = { if (!open && onFold != null && typed.isEmpty()) onFold(true) else menu = true },
          ),
        ).heightIn(min = 52.dp).padding(horizontal = if (onPaste == null) 16.dp else 0.dp),
        contentAlignment = Alignment.Center,
      ) {
        if (typed.isEmpty()) Text(hint, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        // A long one scrolls with its end in sight: that is where the typing is.
        else Text(
          typed, Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
          style = MaterialTheme.typography.titleLarge.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Normal), maxLines = 1, softWrap = false,
        )
        if (onPaste != null) DropdownMenu(menu, { menu = false }) {
          DropdownMenuItem({ Text("Paste") }, { menu = false; onPaste() }, leadingIcon = { Icon(Icons.Outlined.ContentPaste, null) })
          if (typed.isNotEmpty()) DropdownMenuItem({ Text("Copy") }, {
            menu = false
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phone number", typed))
          }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
        }
      }
      if (typed.isNotEmpty() && onDelete != null) Icon(
        Icons.AutoMirrored.Outlined.Backspace, "Delete the last digit",
        Modifier.clip(CircleShape).combinedClickable(onLongClickLabel = "Clear", onLongClick = onClear, onClick = onDelete).padding(12.dp).size(24.dp),
      )
      else if (onPaste != null) IconButton(onPaste) { Icon(Icons.Outlined.ContentPaste, "Paste a number") }
    }
  }
}

/** The phone number that was copied, null when what was copied has none. */
fun copiedNumber(context: Context): String? =
  context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.let { numberIn(it.toString()) }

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
