package app.coco.assistant.voice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the microphone gives, in samples a second. Its pieces are 10 ms long. */
const val RATE = 16_000
const val PIECE = RATE / 100

/** How strong a sound is, from 0 to 32768. */
fun loud(piece: ShortArray): Double {
  var sum = 0.0
  for (s in piece) sum += s.toDouble() * s
  return if (piece.isEmpty()) 0.0 else sqrt(sum / piece.size)
}

fun List<ShortArray>.join(): ShortArray {
  val all = ShortArray(sumOf { it.size })
  var at = 0
  for (piece in this) {
    piece.copyInto(all, at)
    at += piece.size
  }
  return all
}

/** Notices when someone speaks. */
class Speech(private val clock: () -> Long) {
  private var room = 100.0

  /** When the last loud enough piece came; null before the first. */
  var spoke: Long? = null
    private set

  fun hear(piece: ShortArray) {
    val loudness = loud(piece)
    // How loud the room is by itself: a quieter moment counts at once, a louder one only slowly.
    room = if (loudness < room) max(loudness, 1.0) else room * 1.0005
    if (loudness >= min(max(room * 4, 150.0), 900.0)) spoke = clock()
  }

  /** For how long nobody has spoken, in ms. */
  val quiet: Long get() = spoke?.let { clock() - it } ?: Long.MAX_VALUE
}
