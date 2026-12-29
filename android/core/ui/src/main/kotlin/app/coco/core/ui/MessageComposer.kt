package app.coco.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writing a message, along the bottom of a conversation and of Peek: the field, and one round button that is the microphone
 * while there is nothing to send, and turns into Send once there is. Spoken into, the whole bar is the sound wave, or the words appear in it as they are said (DESIGN.md §6).
 *
 * With [onAttach] it has a button to add something; what was added is shown in [attached], above the text, and can be sent
 * without any. With [emoji] a smiley opens [EmojiPanel] in the keyboard's place: for a bar at the very bottom of the
 * screen, in something with `imePadding()`. Holding Send does [onHoldSend]: sending it later ([SendLaterSheet]).
 * With [enterSends] the keyboard's Enter key sends; on a real keyboard Shift+Enter still begins a new line.
 */
@Composable
fun MessageComposer(
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  onSend: () -> Unit,
  modifier: Modifier = Modifier,
  emoji: Boolean = false,
  onAttach: (() -> Unit)? = null,
  attached: (@Composable () -> Unit)? = null,
  onHoldSend: (() -> Unit)? = null,
  enterSends: Boolean = false,
) {
  val dictation = rememberDictation(value, onValueChange)
  // The field with its cursor. A text that comes from elsewhere (a draft, what was said) has it at the end.
  var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
  if (typed.text != value) typed = TextFieldValue(value, TextRange(value.length))
  fun edit(new: TextFieldValue) {
    val changed = new.text != typed.text
    typed = new
    if (changed) {
      dictation?.cancel()
      onValueChange(new.text)
    }
  }
  val focus = remember { FocusRequester() }
  val panel = if (emoji) rememberEmojiPlace(focus) else null
  val sendable = value.isNotBlank() || attached != null
  fun enter() {
    if (!sendable) return
    dictation?.cancel()
    onSend()
  }
  // Speaking that began with the round button also ends there: Send doesn't take its place under the finger.
  var roundMicrophone by remember { mutableStateOf(!sendable) }
  if (dictation?.hearing == null) roundMicrophone = !sendable

  Column(modifier.fillMaxWidth()) {
    val pill = Modifier.heightIn(min = 48.dp).background(CocoTheme.colors.card, RoundedCornerShape(24.dp)).border(1.dp, CocoTheme.colors.divider, RoundedCornerShape(24.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
      val round = Modifier.padding(start = 8.dp).size(48.dp)
      if (dictation?.waves == true) {
        Row(Modifier.weight(1f).then(pill).padding(end = 18.dp), verticalAlignment = Alignment.CenterVertically) { VoiceWave(dictation, done = false) }
        VoiceDoneButton(dictation, round)
        return@Row
      }
      val style = MaterialTheme.typography.bodyLarge
      val quiet = MaterialTheme.colorScheme.onSurfaceVariant
      Column(Modifier.weight(1f).then(pill)) {
        attached?.invoke()
        Row(verticalAlignment = Alignment.Bottom) {
          if (panel != null) IconButton(panel::toggle, Modifier.size(48.dp)) {
            if (panel.open) Icon(Icons.Outlined.Keyboard, "Keyboard", tint = quiet) else Icon(Icons.Outlined.EmojiEmotions, "Emoji", tint = quiet)
          }
          BasicTextField(
            value = typed,
            onValueChange = ::edit,
            textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (enterSends) ImeAction.Send else ImeAction.Default),
            keyboardActions = KeyboardActions(onSend = { enter() }),
            maxLines = 6,
            modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
              val sends = enterSends && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed
              if (sends && e.type == KeyEventType.KeyDown) enter()
              sends
            }.focusRequester(focus).onFocusChanged { if (it.isFocused) panel?.writing() },
            decorationBox = { field ->
              Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = if (panel == null) 18.dp else 2.dp, end = if (onAttach == null) 18.dp else 0.dp, top = 12.dp, bottom = 12.dp),
                contentAlignment = Alignment.CenterStart,
              ) {
                if (value.isEmpty()) Text(placeholder, style = style, color = quiet)
                // As wide as the bar, not as its text: what is written right to left starts at the right.
                Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { field() }
              }
            },
          )
          if (onAttach != null) IconButton(onAttach, Modifier.size(48.dp)) { Icon(Icons.Outlined.AttachFile, "Attach", tint = quiet) }
        }
      }
      SpeakOrSend(dictation, speak = roundMicrophone, sendable, onSend, onHoldSend, round)
    }
    if (panel != null) panel.Panel(onPick = { edit(typed.insert(it)) }, onBackspace = { edit(typed.backspace()) })
  }
}

/** The round button. As the microphone turns into Send, or back, the disc takes the other colour and one sign turns away while the other comes. */
@Composable
private fun SpeakOrSend(dictation: Dictation?, speak: Boolean, sendable: Boolean, onSend: () -> Unit, onHoldSend: (() -> Unit)?, modifier: Modifier) {
  val colors = CocoTheme.colors
  val quiet = MaterialTheme.colorScheme.onSurfaceVariant
  val speaks = speak && dictation != null
  // 0 the microphone, 1 Send. The spring carries the signs a little too far, which the colours don't follow.
  val turn = animateFloatAsState(if (speaks) 0f else 1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "microphone to send")
  val disc = animateColorAsState(if (speaks) colors.card else if (sendable) colors.fill else colors.quiet, spring(stiffness = Spring.StiffnessMediumLow), label = "disc")
  val microphone = Modifier.graphicsLayer {
    val here = 1 - turn.value
    alpha = (here * 2 - 1).coerceIn(0f, 1f)
    scaleX = (0.4f + 0.6f * here).coerceAtLeast(0f)
    scaleY = scaleX
    rotationZ = 90 * turn.value
  }
  val plane = Modifier.graphicsLayer {
    val here = turn.value
    alpha = (here * 2 - 1).coerceIn(0f, 1f)
    scaleX = (0.4f + 0.6f * here).coerceAtLeast(0f)
    scaleY = scaleX
    rotationZ = -90 * (1 - here)
  }
  Box(
    modifier.clip(CircleShape).drawBehind {
      drawRect(disc.value)
      drawCircle(colors.divider, size.minDimension / 2 - 0.5.dp.toPx(), alpha = (1 - turn.value).coerceIn(0f, 1f), style = Stroke(1.dp.toPx()))
    },
    contentAlignment = Alignment.Center,
  ) {
    if (speaks) MicrophoneButton(dictation, Modifier.size(48.dp).then(microphone))
    else {
      if (dictation != null) Icon(Icons.Outlined.Mic, null, microphone, tint = quiet)
      val touch = LocalHapticFeedback.current
      Box(
        Modifier.size(48.dp).combinedClickable(
          enabled = sendable, role = Role.Button, onLongClickLabel = "Send later".takeIf { onHoldSend != null },
          onLongClick = onHoldSend?.let { hold -> { touch.performHapticFeedback(HapticFeedbackType.LongPress); dictation?.cancel(); hold() } },
          onClick = { dictation?.cancel(); onSend() },
        ),
        contentAlignment = Alignment.Center,
      ) { Icon(Icons.AutoMirrored.Filled.Send, "Send", plane, tint = if (sendable) colors.onFill else quiet) }
    }
    if (speaks) Icon(Icons.AutoMirrored.Filled.Send, null, plane, tint = colors.onFill)
  }
}

/** The field of a search and a row and a half of what it finds: there is more. */
private val SEARCH_ROOM = 136.dp

/** The height the keyboard had last, in pixels. */
private var keyboardHeight by mutableIntStateOf(0)

/**
 * The emoji in the place of the keyboard: as one slides away the other takes over its room, so the bar above stays where it
 * is. [open]: the panel was asked for; it stays under the keyboard until that has come up again.
 */
@Stable
private class EmojiPlace(private val showKeyboard: () -> Unit, private val hideKeyboard: () -> Unit) {
  var open by mutableStateOf(false)
    private set
  /** The keyboard is on its way back and the panel gives up its room to it. */
  var leaving by mutableStateOf(false)
    private set
  /** The keyboard is there to look for an emoji: the panel keeps a little room above it. */
  var searching by mutableStateOf(false)
    private set

  fun toggle() {
    if (open) {
      toKeyboard()
      showKeyboard()
    } else {
      open = true
      leaving = false
      hideKeyboard()
    }
  }

  fun toKeyboard() {
    open = false
    leaving = true
    searching = false
  }

  /** The keyboard goes and leaves its room to all the emoji again. */
  fun search(on: Boolean) {
    searching = on
    if (!on) hideKeyboard()
  }

  /** The message was tapped, and has the keyboard now. */
  fun writing() { if (searching) toKeyboard() }

  fun close() {
    open = false
    leaving = false
    searching = false
  }

  @Composable
  fun Panel(onPick: (String) -> Unit, onBackspace: () -> Unit) {
    if (!open && !leaving) return
    val density = LocalDensity.current
    val under = maxOf(WindowInsets.ime.getBottom(density), WindowInsets.navigationBars.getBottom(density))
    val most = LocalWindowInfo.current.containerSize.height / 2
    val whole = with(density) { (if (keyboardHeight > 0) keyboardHeight else 300.dp.roundToPx()).coerceAtMost(most) }
    val bottom = WindowInsets.navigationBars.getBottom(density)
    BackHandler(open) { if (searching) search(false) else close() }
    val room = with(density) { (whole - under).coerceAtLeast(if (searching) SEARCH_ROOM.roundToPx() else 0).toDp() }
    with(density) {
      Box(Modifier.fillMaxWidth().height(room).clipToBounds(), contentAlignment = Alignment.TopCenter) {
        // Always as tall as it will be: only what shows of it changes. A search uses the room there is.
        val height = if (searching) Modifier.height(room) else Modifier.requiredHeight((whole - bottom).coerceAtLeast(1).toDp())
        EmojiPanel(onPick, onBackspace, searching, ::search, Modifier.fillMaxWidth().then(height))
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberEmojiPlace(focus: FocusRequester): EmojiPlace {
  val keyboard = rememberUpdatedState(LocalSoftwareKeyboardController.current)
  val place = remember(focus) { EmojiPlace({ focus.requestFocus(); keyboard.value?.show() }, { keyboard.value?.hide() }) }
  val context = LocalContext.current
  LaunchedEffect(Unit) { EmojiBook.groups(context) } // read by the time the panel opens
  val density = LocalDensity.current
  val now = WindowInsets.ime
  val target = WindowInsets.imeAnimationTarget
  LaunchedEffect(target, density) { snapshotFlow { target.getBottom(density) }.collect { if (it > 0) keyboardHeight = it } }
  // A tap into the text brings the keyboard back too.
  LaunchedEffect(place.open, place.searching) {
    if (!place.open || place.searching) return@LaunchedEffect
    snapshotFlow { target.getBottom(density) }.first { it == 0 }
    snapshotFlow { target.getBottom(density) }.first { it > 0 }
    place.toKeyboard()
  }
  LaunchedEffect(place.leaving) {
    if (!place.leaving) return@LaunchedEffect
    // With a keyboard one can touch, none may come.
    withTimeoutOrNull(1_000) { snapshotFlow { now.getBottom(density) to target.getBottom(density) }.first { (at, to) -> to > 0 && at >= to } }
    place.close()
  }
  return place
}
