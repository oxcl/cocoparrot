package app.coco.assistant.call

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Samples a second: all that speech needs. */
const val RATE = 16_000

/** Finds what someone says in the microphone's sound: from a moment before the first word until a pause. Takes 10 ms pieces. */
class Utterances {
  private val before = ArrayDeque<Piece>()
  @Volatile private var words: MutableList<ShortArray>? = null

  /** Someone is in the middle of saying something. */
  val hearing get() = words != null

  private var pause = 0
  private var room = 100f

  private class Piece(val samples: ShortArray, val loud: Boolean)

  /** What was said so far, without waiting for the pause. */
  fun finish(): ShortArray? = words?.joined().also { forget() }

  /** The whole of what was said, when this [piece] ends it. */
  fun hear(piece: ShortArray): ShortArray? {
    val loudness = loudness(piece)
    // How loud the room is by itself: a quieter moment counts at once, a louder one only slowly.
    room = if (loudness < room) loudness.coerceAtLeast(1f) else room * 1.0005f
    val loud = loudness >= (room * 4).coerceIn(150f, 900f)
    val said = words
    if (said == null) {
      before += Piece(piece.copyOf(), loud)
      if (before.size > BEFORE) before.removeFirst()
      if (before.takeLast(START_WITHIN).count { it.loud } >= START) {
        words = before.mapTo(mutableListOf()) { it.samples }
        before.clear()
        pause = 0
      }
      return null
    }
    said += piece.copyOf()
    pause = if (loud) 0 else pause + 1
    if (pause < PAUSE && said.size < LONGEST) return null
    forget()
    return said.joined()
  }

  fun forget() {
    words = null
    before.clear()
  }

  private fun List<ShortArray>.joined() = ShortArray(sumOf { it.size }).also { all ->
    var at = 0
    for (piece in this) {
      piece.copyInto(all, at)
      at += piece.size
    }
  }

  private companion object {
    const val BEFORE = 40
    const val START = 10
    const val START_WITHIN = 20
    /** Who goes on after it is waited for by the server, which hears that the sentence isn't whole. */
    const val PAUSE = 60
    const val LONGEST = 6_000 // a minute
  }
}

/** The effective strength of a sound, 0 to 32768. */
fun loudness(samples: ShortArray): Float {
  var sum = 0f
  for (s in samples) sum += s.toFloat() * s
  return sqrt(sum / samples.size.coerceAtLeast(1))
}

/** A recording as a WAV file. */
fun wav(samples: ShortArray): ByteArray {
  val out = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
  out.put("RIFF".encodeToByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".encodeToByteArray())
  out.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
  out.put("data".encodeToByteArray()).putInt(samples.size * 2)
  out.asShortBuffer().put(samples)
  return out.array()
}
