package app.coco.assistant.call

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Finds what someone says in the microphone's sound: from a moment before the first word until a pause. Takes 10 ms pieces. */
class Utterances {
  private val before = ArrayDeque<Piece>()
  private var words: MutableList<ShortArray>? = null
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
    const val PAUSE = 80
    const val LONGEST = 6_000 // a minute
  }
}

/** A recording as a WAV file, at 16 kHz where the [rate] allows it: that is all speech needs, and it is sent sooner. */
fun wav(samples: ShortArray, rate: Int): ByteArray {
  val step = (rate / 16_000).coerceAtLeast(1).takeIf { rate % 16_000 == 0 } ?: 1
  val count = samples.size / step
  val out = ByteBuffer.allocate(44 + count * 2).order(ByteOrder.LITTLE_ENDIAN)
  out.put("RIFF".encodeToByteArray()).putInt(36 + count * 2).put("WAVEfmt ".encodeToByteArray())
  out.putInt(16).putShort(1).putShort(1).putInt(rate / step).putInt(rate / step * 2).putShort(2).putShort(16)
  out.put("data".encodeToByteArray()).putInt(count * 2)
  for (i in 0 until count) {
    var sum = 0
    for (j in 0 until step) sum += samples[i * step + j]
    out.putShort((sum / step).toShort())
  }
  return out.array()
}
