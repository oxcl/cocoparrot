package app.coco.assistant.quick

import app.coco.assistant.voice.BANDS
import app.coco.assistant.voice.SIZE
import app.coco.assistant.voice.fourier
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What Kirinki hears of a sound, worked out only once while it grows: 80 bands every 10 ms, as NVIDIA's NeMo does it. [bands]: how much of
 * each frequency is in each band; [window]: the shape of a frame. Both come with the model.
 */
class Mel(bands: FloatArray, private val window: FloatArray) {
  private val across = SIZE / 2 + 1
  private val filters = List(BANDS) { b ->
    val from = b * across
    val first = (0 until across).firstOrNull { bands[from + it] != 0f } ?: 0
    val last = (0 until across).lastOrNull { bands[from + it] != 0f } ?: 0
    first to bands.copyOfRange(from + first, from + last + 1)
  }
  private var sound = FloatArray(16_000)
  private var size = 0
  private var before = 0f
  private val done = ArrayList<FloatArray>()
  private val re = DoubleArray(SIZE)
  private val im = DoubleArray(SIZE)
  val frames get() = done.size

  fun add(piece: ShortArray) {
    if (size + piece.size > sound.size) sound = sound.copyOf(sound.size * 2)
    for (s in piece) {
      val now = s / 32768f
      sound[size] = if (size == 0) now else now - 0.97f * before
      size++
      before = now
    }
    val half = window.size / 2
    while (done.size * HOP + half <= size) done += frame(done.size * HOP - half)
  }

  private fun frame(from: Int): FloatArray {
    re.fill(0.0)
    im.fill(0.0)
    for (i in window.indices) if (from + i >= 0) re[i] = (sound[from + i] * window[i]).toDouble()
    fourier(re, im)
    return FloatArray(BANDS) { b ->
      val (first, weights) = filters[b]
      var sum = 0.0
      for (i in weights.indices) sum += weights[i] * (re[first + i] * re[first + i] + im[first + i] * im[first + i])
      ln(sum + SILENCE).toFloat()
    }
  }

  /** Bands × frames, each band around 0 and equally wide. */
  fun features(): FloatArray {
    val out = FloatArray(BANDS * frames)
    for (b in 0 until BANDS) {
      val mean = done.sumOf { it[b].toDouble() } / frames
      val wide = sqrt(done.sumOf { (it[b] - mean).pow(2) } / maxOf(frames - 1, 1)) + 1e-5
      done.forEachIndexed { f, frame -> out[b * frames + f] = ((frame[b] - mean) / wide).toFloat() }
    }
    return out
  }

  private companion object {
    const val HOP = 160
    val SILENCE = 2.0.pow(-24)
  }
}
