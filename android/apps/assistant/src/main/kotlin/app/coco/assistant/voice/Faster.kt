package app.coco.assistant.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Makes speech faster without making it higher (WSOLA): it leaves out short pieces, where the sound before and after them fits best. */
class Faster(private val speed: Double) {
  private var sound = ShortArray(0)

  /** Where the next piece should come from, and what would follow the last one. */
  private var at = REACH.toDouble()
  private var next = 0

  /** Takes more sound and gives back what is ready. */
  fun push(more: ShortArray): ShortArray {
    sound += more
    val out = ArrayList<ShortArray>()
    while (max(at + REACH, next.toDouble()) + 2 * STEP <= sound.size) {
      val from = best(at.roundToInt())
      out += ShortArray(STEP) { (sound[next + it] * (1 - FADE[it]) + sound[from + it] * FADE[it]).roundToInt().toShort() }
      next = from + STEP
      at += STEP * speed
    }
    // What is behind both isn't needed any more.
    val gone = max(0, min(next, floor(at).toInt() - REACH))
    sound = sound.copyOfRange(gone, sound.size)
    next -= gone
    at -= gone
    return out.join()
  }

  /** The rest. */
  fun end(): ShortArray = sound.copyOfRange(min(next, sound.size), sound.size).also {
    sound = ShortArray(0)
    next = 0
    at = REACH.toDouble()
  }

  private fun best(at: Int): Int {
    var best = at
    var most = Double.NEGATIVE_INFINITY
    for (from in at - REACH..at + REACH step 2) {
      var alike = 0f
      var power = 1f
      for (i in 0 until STEP step 2) {
        val there = sound[from + i].toFloat()
        alike += sound[next + i] * there
        power += there * there
      }
      val score = alike / sqrt(power.toDouble())
      if (score > most) {
        most = score
        best = from
      }
    }
    return best
  }

  private companion object {
    /** Given out at a time, and how far from its place a piece may be taken. */
    const val STEP = 480
    const val REACH = 300
    val FADE = FloatArray(STEP) { (0.5 - 0.5 * cos(PI * (it + 0.5) / STEP)).toFloat() }
  }
}
