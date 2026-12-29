package app.coco.assistant.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Whose voice it is, as numbers: the sound as WeSpeaker's CAM++ model wants it, and how alike two voices are.
// The features are those of Kaldi (80 mel bands, 25 ms windows every 10 ms), less their mean.

/** From how alike a voice on it is the user's. Two people came to 0.39 at most, the same one to 0.46 at least; short speech comes out lower. */
const val ALIKE = 0.35

/** From little speech it may come out that much lower than it is. */
const val UNSURE = 0.12

/** Less speech than this doesn't tell whose it is; so much is as good as more. */
private const val ENOUGH_SECONDS = 1.2
private const val PLENTY_SECONDS = 2.5

enum class Whose { You, MaybeYou, SomeoneElse }

fun whose(heard: Heard): Whose {
  val (seconds, alikeness) = heard
  val maybe = seconds < ENOUGH_SECONDS || (seconds < PLENTY_SECONDS && alikeness >= ALIKE - UNSURE)
  return if (alikeness >= ALIKE) Whose.You else if (maybe) Whose.MaybeYou else Whose.SomeoneElse
}

/** Turns features (frames × [BANDS]) into the numbers of a voice. */
fun interface VoiceModel {
  fun run(features: FloatArray, frames: Int): FloatArray
}

const val BANDS = 80
private const val WINDOW = 400
internal const val SIZE = 512

/** More than this at once tells little more, and takes longer. */
private const val MOST = RATE * 3

/** Knows the voice in [sample], some seconds of it, again in other sound. */
class Voiceprint(private val model: VoiceModel, sample: ShortArray) {
  // The model takes only a few seconds at once: together they say more.
  private val mine = normal(
    sample.toList().chunked(MOST).filter { it.size >= MOST / 2 }.mapNotNull { embed(it.toShortArray()).second }
      .reduceOrNull { sum, v -> FloatArray(sum.size) { sum[it] + v[it] } } ?: throw IllegalArgumentException("There is no voice in the sample"),
  )

  fun compare(sound: ShortArray): Heard {
    val (seconds, voice) = embed(sound)
    var alike = 0.0
    voice?.forEachIndexed { i, v -> alike += v * mine[i] }
    return Heard(seconds, alike)
  }

  /** How much speech there was, and its voice, of length 1, if that was enough. */
  private fun embed(sound: ShortArray): Pair<Double, FloatArray?> {
    val speech = voiced(sound)
    val seconds = speech.size / RATE.toDouble()
    if (seconds < 0.3) return seconds to null
    val some = speech.copyOf(minOf(speech.size, MOST))
    return seconds to normal(model.run(features(some), frames(some)))
  }

  private fun normal(voice: FloatArray): FloatArray {
    val length = sqrt(voice.sumOf { it.toDouble() * it }).toFloat()
    return FloatArray(voice.size) { voice[it] / length }
  }
}

/** Only where someone speaks: pieces of 10 ms that aren't much quieter than the loud ones. */
fun voiced(sound: ShortArray): ShortArray {
  val pieces = List(sound.size / PIECE) { sound.copyOfRange(it * PIECE, (it + 1) * PIECE) }
  val louds = pieces.map(::loud)
  val loudest = louds.sorted().getOrElse((pieces.size * 0.9).toInt()) { 0.0 }
  return pieces.filterIndexed { i, _ -> louds[i] > loudest * 0.08 }.join()
}

fun frames(samples: ShortArray) = (samples.size - WINDOW) / PIECE + 1

fun features(samples: ShortArray): FloatArray {
  val frames = frames(samples)
  val all = FloatArray(frames * BANDS)
  val re = DoubleArray(SIZE)
  val im = DoubleArray(SIZE)
  for (f in 0 until frames) {
    val from = f * PIECE
    var mean = 0.0
    for (i in 0 until WINDOW) mean += samples[from + i] / 32768.0 / WINDOW
    re.fill(0.0)
    im.fill(0.0)
    for (i in 0 until WINDOW) {
      val before = samples[from + max(0, i - 1)] / 32768.0 - mean
      re[i] = (samples[from + i] / 32768.0 - mean - 0.97 * before) * SHAPE[i]
    }
    fourier(re, im)
    FILTERS.forEachIndexed { band, (first, weights) ->
      var sum = 0.0
      weights.forEachIndexed { i, w -> sum += w * (re[first + i] * re[first + i] + im[first + i] * im[first + i]) }
      all[f * BANDS + band] = ln(max(sum, 1.1920929e-7)).toFloat()
    }
  }
  for (band in 0 until BANDS) {
    var mean = 0.0
    for (f in 0 until frames) mean += all[f * BANDS + band] / frames
    for (f in 0 until frames) all[f * BANDS + band] -= mean.toFloat()
  }
  return all
}

private val SHAPE = DoubleArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1))).pow(0.85) }
private val COS = DoubleArray(SIZE / 2) { cos(-2 * PI * it / SIZE) }
private val SIN = DoubleArray(SIZE / 2) { sin(-2 * PI * it / SIZE) }

private fun mel(hz: Double) = 1127 * ln(1 + hz / 700)

/** For each band the first frequency it takes, and how much of it and of those after it. */
private val FILTERS: List<Pair<Int, DoubleArray>> = run {
  val low = mel(20.0)
  val width = (mel(8000.0) - low) / (BANDS + 1)
  List(BANDS) { band ->
    val left = low + band * width
    val at = (0 until SIZE / 2).map { it to (mel(it * RATE.toDouble() / SIZE) - left) / width }.filter { it.second > 0 && it.second < 2 }
    (at.firstOrNull()?.first ?: 0) to DoubleArray(at.size) { i -> at[i].second.let { if (it <= 1) it else 2 - it } }
  }
}

/** In place, for [SIZE] numbers. */
internal fun fourier(re: DoubleArray, im: DoubleArray) {
  var j = 0
  for (i in 1 until SIZE) {
    var bit = SIZE shr 1
    while (j and bit != 0) {
      j = j xor bit
      bit = bit shr 1
    }
    j = j xor bit
    if (i < j) {
      re[i] = re[j].also { re[j] = re[i] }
      im[i] = im[j].also { im[j] = im[i] }
    }
  }
  var size = 2
  while (size <= SIZE) {
    val half = size / 2
    for (k in 0 until half) {
      val c = COS[k * (SIZE / size)]
      val s = SIN[k * (SIZE / size)]
      for (i in k until SIZE step size) {
        val r = re[i + half] * c - im[i + half] * s
        val m = re[i + half] * s + im[i + half] * c
        re[i + half] = re[i] - r
        im[i + half] = im[i] - m
        re[i] += r
        im[i] += m
      }
    }
    size *= 2
  }
}
