package app.coco.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/** How far the microphone is. While it is [Recording] the words aren't known yet, [Live] they appear as they are said. */
enum class Hearing { Starting, Recording, Writing, Live }

/** Voice to text. An app that has it provides [LocalMicrophone] (core:voice), and every shared field with text shows the button. */
@Stable
interface Microphone {
  /** Which field is spoken into, if any. */
  val field: Any?
  val hearing: Hearing?

  /** How loud every moment was since it listens, 0 to 1, the newest last. */
  val levels: List<Float>

  /** Speaking into [field] begins. [onText] gets all that was said, each time more of it is known. */
  fun listen(field: Any, onText: (String) -> Unit)

  /** That was all. The rest of the text still comes. */
  fun done()

  /** Forgets what wasn't written yet. */
  fun cancel()
}

val LocalMicrophone = staticCompositionLocalOf<Microphone?> { null }

/** The length of one of [Microphone.levels]. */
const val LEVEL_MS = 80

/** The microphone as one text field sees it. */
@Stable
class Dictation internal constructor(private val mic: Microphone) {
  internal var text by mutableStateOf("")
  internal var onText: (String) -> Unit = {}

  val hearing: Hearing? get() = mic.hearing.takeIf { mic.field === this }
  val levels: List<Float> get() = mic.levels

  /** The bar of the field is a sound wave now: there are no words to show yet. */
  val waves: Boolean get() = hearing == Hearing.Recording || hearing == Hearing.Writing

  /** What is said goes behind what is there already, or takes its place ([afresh]). */
  fun start(afresh: Boolean = false) {
    val before = if (afresh) "" else text
    mic.listen(this) { said -> onText(spoken(before, said)) }
  }

  fun done() = mic.done()

  fun cancel() { if (mic.field === this) mic.cancel() }
}

/** [said] behind what was there [before]. */
internal fun spoken(before: String, said: String): String = when {
  said.isEmpty() -> before
  before.isEmpty() || before.last().isWhitespace() -> before + said
  else -> "$before $said"
}

/** For a field with [text]; null in an app without voice to text. A field that goes away stops listening. */
@Composable
fun rememberDictation(text: String, onText: (String) -> Unit): Dictation? {
  val mic = LocalMicrophone.current ?: return null
  val dictation = remember(mic) { Dictation(mic) }
  dictation.text = text
  dictation.onText = onText
  DisposableEffect(dictation) { onDispose { dictation.cancel() } }
  return dictation
}

/** Starts listening, and stops it where the words appear live. */
@Composable
fun MicrophoneButton(dictation: Dictation, modifier: Modifier = Modifier, afresh: Boolean = false) = when (dictation.hearing) {
  Hearing.Live -> IconButton(dictation::done, modifier) {
    Loudness(dictation)
    Icon(Icons.Filled.Stop, "Stop listening", tint = MaterialTheme.colorScheme.primary)
  }
  Hearing.Starting -> IconButton(dictation::cancel, modifier) { CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "Starting the microphone" }, strokeWidth = 2.dp) }
  else -> IconButton({ dictation.start(afresh) }, modifier) { Icon(Icons.Outlined.Mic, "Speak", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** A disc behind the button that grows with the voice. */
@Composable
private fun Loudness(dictation: Dictation) {
  val color = MaterialTheme.colorScheme.primaryContainer
  val loud by animateFloatAsState(dictation.levels.lastOrNull() ?: 0f, tween(2 * LEVEL_MS), label = "loudness")
  Canvas(Modifier.size(40.dp)) { drawCircle(color, size.minDimension / 2 * (0.6f + 0.4f * loud)) }
}

/** In place of a bar's field while [Dictation.waves]: never mind, the voice, and done (none when the bar has a button for that). */
@Composable
fun RowScope.VoiceWave(dictation: Dictation, done: Boolean = true) {
  val writing = dictation.hearing == Hearing.Writing
  IconButton(dictation::cancel) { Icon(Icons.Outlined.Close, "Cancel the recording") }
  Wave(dictation.levels, writing, Modifier.weight(1f))
  if (done) IconButton(dictation::done, enabled = !writing) { DoneIcon(writing) }
}

/** The round button that ends the recording, in place of Send. */
@Composable
internal fun VoiceDoneButton(dictation: Dictation, modifier: Modifier = Modifier) {
  val writing = dictation.hearing == Hearing.Writing
  val colors = CocoTheme.colors
  FilledIconButton(
    dictation::done, modifier, enabled = !writing,
    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.fill, contentColor = colors.onFill),
  ) { DoneIcon(writing) }
}

@Composable
private fun DoneIcon(writing: Boolean) =
  if (writing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.Check, "Write it down")

/** So many levels the wave stays behind the voice: they come from the phone in bursts, and it has to run on in between. */
private const val WAVE_LAG = 3f

/**
 * How far the wave has run, in bars, [ms] after it was [at], when there are [levels] levels by now. It runs evenly, at the pace of the voice, and only
 * leans a little towards staying [WAVE_LAG] behind.
 */
internal fun waveAt(at: Float, levels: Int, ms: Float): Float {
  val pace = (1 + 0.1f * (levels - at - WAVE_LAG)).coerceIn(0f, 3f)
  return (at + ms / LEVEL_MS * pace).coerceAtMost(levels.toFloat())
}

/** The voice of the last seconds, running to the left. It stands still and pales while the words are being written. */
@Composable
private fun Wave(levels: List<Float>, writing: Boolean, modifier: Modifier = Modifier) {
  val scheme = MaterialTheme.colorScheme
  val color = if (writing) scheme.onSurfaceVariant.copy(alpha = 0.5f) else scheme.onSurface
  var at by remember { mutableFloatStateOf(levels.size - WAVE_LAG) }
  LaunchedEffect(levels, writing) {
    if (writing) return@LaunchedEffect
    var last = withInfiniteAnimationFrameMillis { it }
    while (true) withInfiniteAnimationFrameMillis { now ->
      at = waveAt(at, levels.size, (now - last).toFloat())
      last = now
    }
  }
  Canvas(modifier.fillMaxWidth().height(32.dp).clipToBounds().semantics { contentDescription = if (writing) "Writing it down" else "Listening"; liveRegion = LiveRegionMode.Polite }) {
    val wide = 3.dp.toPx()
    val pitch = 6.dp.toPx()
    val middle = size.height / 2
    var bar = floor(at).toInt()
    while (true) {
      val x = size.width + wide - (at - bar) * pitch
      if (x < -wide) break
      val high = (levels.getOrElse(bar) { 0f } * (size.height - wide)).coerceAtLeast(0.1f)
      drawLine(color, Offset(x, middle - high / 2), Offset(x, middle + high / 2), wide, StrokeCap.Round)
      bar--
    }
  }
}

/** The wave under a field of a form, which stays as it is. */
@Composable
internal fun VoiceWaveRow(dictation: Dictation) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { VoiceWave(dictation) }
