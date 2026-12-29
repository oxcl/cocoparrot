package app.coco.assistant.voice

/**
 * What the model hears, in time with the microphone. What was held back (while it wasn't known who speaks, or while there was no
 * connection yet) comes late: it is made faster, and pauses are left out, until it has caught up.
 */
class Ear {
  private val waiting = ArrayDeque<ShortArray>()
  private var at = 0
  private var samples = 0
  private var faster: Faster? = null

  fun send(pieces: List<ShortArray>) {
    for (piece in pieces) {
      val late = samples > LATE
      if (late && loud(piece) < PAUSE_LOUDNESS) continue
      if (late) put((faster ?: Faster(HURRY).also { faster = it }).push(piece))
      else {
        faster?.let { put(it.end()) }
        faster = null
        put(piece)
      }
    }
  }

  private fun put(sound: ShortArray) {
    if (sound.isEmpty()) return
    waiting.addLast(sound)
    samples += sound.size
    while (samples > MOST) samples -= waiting.removeFirst().size - at.also { at = 0 }
  }

  /** The next [size] samples; silence where there is nothing. */
  fun take(size: Int): ShortArray {
    val out = ShortArray(size)
    var done = 0
    while (done < size) {
      val piece = waiting.firstOrNull() ?: break
      val n = minOf(size - done, piece.size - at)
      piece.copyInto(out, done, at, at + n)
      done += n
      at += n
      samples -= n
      if (at == piece.size) {
        waiting.removeFirst()
        at = 0
      }
    }
    return out
  }

  private companion object {
    const val HURRY = 1.4
    const val LATE = RATE * 12 / 100
    const val PAUSE_LOUDNESS = 100.0
    const val MOST = RATE * 20
  }
}
