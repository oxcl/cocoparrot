package app.coco.assistant.voice

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

// Whether what the microphone hears is what the assistant says: compares the two sounds, wherever in the last moments it was said.

/** Plenty for a voice, and quick. */
private const val COMPARED_RATE = 4000

/** The sound may come back so much later. */
const val LATEST_SECONDS = 0.6

/** From so much alikeness it is the same. In recordings its own voice had 0.34 to 0.84, the user's into it mostly 0.1 to 0.25. */
private const val SAME = 0.32

/** Fewer samples, and the differences between them: low tones are alike in all voices. */
private fun sharp(samples: ShortArray, rate: Int): FloatArray {
  val by = rate / COMPARED_RATE
  var before = 0f
  return FloatArray(samples.size / by) { i ->
    var sum = 0f
    for (j in i * by until (i + 1) * by) sum += samples[j]
    val now = sum / by
    (if (i == 0) 0f else now - before).also { before = now }
  }
}

private fun energy(samples: FloatArray, size: Int = samples.size): Double {
  var sum = 0.0
  for (i in 0 until size) sum += samples[i].toDouble() * samples[i]
  return sum
}

/** [heard] by the microphone; [said] by the assistant, longer, at a [rate] that 4000 divides. From 0 to 1. */
fun alikeSounds(heard: ShortArray, said: ShortArray, rate: Int): Double {
  val a = sharp(heard, RATE)
  val b = sharp(said, rate)
  if (a.isEmpty() || b.size < a.size) return 0.0
  val mine = energy(a)
  // A quiet moment is like anything.
  val least = energy(b) / b.size * a.size * 0.09
  var there = energy(b, a.size)
  var best = 0.0
  for (from in 0..b.size - a.size) {
    var sum = 0f
    for (i in a.indices) sum += a[i] * b[from + i]
    val both = mine * max(there, least)
    if (both > 0) best = max(best, abs(sum) / sqrt(both))
    if (from + a.size < b.size) there += b[from + a.size].toDouble() * b[from + a.size] - b[from].toDouble() * b[from]
  }
  return best
}

fun isSame(alikeness: Double) = alikeness >= SAME
