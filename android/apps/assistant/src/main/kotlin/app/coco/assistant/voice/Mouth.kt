package app.coco.assistant.voice

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * What the model says, on its way to the loudspeaker: it can hold its tongue in between and go on where it was, or be silenced for
 * the rest of an answer. Remembers what really sounded.
 */
class Mouth(private val clock: () -> Long) : Voice {
  private enum class State { On, Paused, Dropped }

  /** Comes in while it is paused or catches up. */
  private val waiting = ArrayDeque<ShortArray>()
  private var state = State.On

  /** For how many pieces nothing came, while it is dropped. */
  private var silence = 0
  private val sounded = ArrayDeque<ShortArray>()
  private var rate = 0
  private var now: Said? = null
  private var spoke: Long? = null
  private var quiet = QUIET_PIECES

  override val paused get() = state == State.Paused

  /** Whether it was interrupted, and that answer isn't over. */
  val dropped get() = state == State.Dropped

  /** The speech that the microphone may be hearing now. */
  override val saying: Said? get() = now.takeIf { paused || spoke.let { it != null && clock() - it < ECHO_MS } }

  override fun pause() {
    state = State.Paused
  }

  override fun goOn() {
    if (paused) state = State.On
  }

  /** What it was saying isn't heard any more. */
  fun drop() {
    state = State.Dropped
    waiting.clear()
    silence = 0
  }

  /** Takes 10 ms of the model's voice at [rate] and gives back what is to sound now. [onBegins]: it begins to be heard; it may be dropped there. */
  fun say(piece: ShortArray, rate: Int, onBegins: () -> Unit): ShortArray {
    if (rate != this.rate) sounded.clear()
    this.rate = rate
    if (state == State.Dropped) {
      silence = if (isGap(piece)) silence + 1 else 0
      if (silence >= OVER_PIECES) state = State.On
    } else {
      waiting.addLast(piece)
      if (waiting.size > KEPT_PIECES) waiting.removeFirst()
    }
    var out = ShortArray(piece.size)
    if (state == State.On) {
      // Gaps between words get shorter until it has caught up.
      while (waiting.size > 1 && isGap(waiting.first())) waiting.removeFirst()
      waiting.removeFirstOrNull()?.let { out = it }
    }
    val audible = loud(out) >= AUDIBLE
    if (audible && quiet >= QUIET_PIECES) {
      onBegins()
      if (dropped) out = ShortArray(piece.size)
      else now = object : Said {
        override val rate get() = this@Mouth.rate
        override fun last(seconds: Double) = this@Mouth.last(seconds)
      }
    }
    if (audible && !dropped) {
      spoke = clock()
      quiet = 0
    } else quiet++
    sounded.addLast(out)
    if (sounded.size > SOUNDED_PIECES) sounded.removeFirst()
    return out
  }

  /** What sounded in the last [seconds], and 0.1 s more: the clocks aren't exact. */
  private fun last(seconds: Double): ShortArray {
    val all = ShortArray(((seconds + 0.1) * rate).roundToInt())
    val samples = sounded.takeLast(ceil(seconds * 100).toInt()).join()
    val from = max(0, (seconds * rate).roundToInt() - samples.size)
    samples.copyInto(all, from, 0, minOf(samples.size, all.size - from))
    return all
  }

  private fun isGap(piece: ShortArray) = piece.all { it in -GAP..GAP }

  // Pieces are 10 ms.
  private companion object {
    /** Quieter than this is a gap between words. */
    const val GAP = 98
    const val KEPT_PIECES = 1600

    /** What was dropped is over after so much silence: between its words there is up to 0.5 s, before another answer much more. */
    const val OVER_PIECES = 60

    /** It speaks when it is this loud, begins to after so many quiet pieces, and the microphone may still bring it for so long. */
    const val AUDIBLE = 60.0
    const val QUIET_PIECES = 30
    const val ECHO_MS = 300L
    const val SOUNDED_PIECES = 200
  }
}
