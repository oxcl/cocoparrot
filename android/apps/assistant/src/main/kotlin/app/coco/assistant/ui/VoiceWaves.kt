package app.coco.assistant.ui

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.coco.assistant.voice.Levels
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoTheme
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** The moving picture of the voices: [level] is how strong it is, [coco] how much of it is Coco's (0: the user's). */
class Waves {
  var time by mutableFloatStateOf(0f)
    internal set
  var level by mutableFloatStateOf(0f)
    internal set
  var coco by mutableFloatStateOf(0f)
    internal set

  /** Up quickly, down slowly, so that syllables flow into each other. */
  internal fun move(seconds: Float, user: Float, voice: Float) {
    val louder = maxOf(user, voice)
    level += (louder - level) * (1 - exp(-seconds * if (louder > level) 18f else 5f))
    if (louder > 0.12f) coco += ((if (voice > 0.12f) 1f else 0f) - coco) * (1 - exp(-seconds * 6f))
    time += seconds * (0.6f + 1.8f * level)
  }
}

/** Follows [levels] on every frame. Without them (nobody is listened to) the waves lie still. */
@Composable
fun rememberWaves(levels: Levels?): Waves {
  val waves = remember { Waves() }
  LaunchedEffect(levels) {
    var last = 0L
    while (levels != null || waves.level > 0.01f) {
      withInfiniteAnimationFrameNanos { now ->
        if (last != 0L) waves.move(((now - last) / 1e9f).coerceAtMost(0.1f), levels?.user ?: 0f, levels?.assistant ?: 0f)
        last = now
      }
    }
  }
  return waves
}

private class Wave(val height: Float, val width: Float, val speed: Float, val start: Float)

private val WAVES = listOf(Wave(1f, 1.1f, 0.9f, 0f), Wave(0.8f, 1.6f, -1.2f, 2f), Wave(0.62f, 2.1f, 1.6f, 4f), Wave(0.42f, 2.7f, -2.1f, 1f))
private val OF_USER = listOf(Accents.Blue, Accents.Green, Accents.Blue, Accents.Green).map { it.fill }
private const val STEPS = 96

/** Soft layers of colour that rise with whoever speaks: cool while Coco listens, warm while it talks. They rest [floor] above the lower edge. */
@Composable
fun VoiceWaves(waves: Waves, floor: Dp, modifier: Modifier = Modifier) {
  val star = CocoTheme.colors.star
  val ofCoco = remember(star) { listOf(Accents.Orange.fill, star, Accents.Orange.fill, Accents.Blue.fill) }
  Canvas(modifier) {
    WAVES.forEachIndexed { i, wave ->
      val color = lerp(OF_USER[i], ofCoco[i], waves.coco)
      val rise = (5.dp + 50.dp * waves.level).toPx() * wave.height
      val middle = size.height - (floor + 14.dp + 14.dp * waves.level).toPx()
      fun y(step: Int): Float {
        val x = step / STEPS.toFloat()
        val phase = 2 * PI.toFloat() * wave.width * x + waves.time * wave.speed + wave.start
        return middle - rise * (0.35f + 0.65f * sin(PI.toFloat() * x).coerceAtLeast(0f).pow(1.5f)) * (0.65f * sin(phase) + 0.35f * sin(1.7f * phase + waves.time))
      }
      val path = Path()
      path.moveTo(0f, y(0))
      for (step in 1..STEPS) path.lineTo(size.width * step / STEPS, y(step))
      drawPath(path, color.copy(alpha = 0.55f + 0.4f * waves.level), style = Stroke(1.5.dp.toPx()))
      path.lineTo(size.width, size.height)
      path.lineTo(0f, size.height)
      path.close()
      drawPath(path, Brush.verticalGradient(listOf(color.copy(alpha = 0.22f + 0.28f * waves.level), color.copy(alpha = 0.03f)), startY = middle - rise, endY = size.height))
    }
  }
}
