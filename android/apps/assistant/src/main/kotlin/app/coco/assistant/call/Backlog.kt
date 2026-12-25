package app.coco.assistant.call

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * What was said before the call could carry it. The microphone runs from the moment the card opens; until the connection
 * stands its sound waits here, and is then sent ahead of the live sound without its silences and a little faster (at the same
 * pitch), until it has caught up. From there on the sound passes through untouched.
 *
 * Works on 10 ms pieces of 16-bit mono, on the recorder's thread only.
 */
class Backlog(sampleRate: Int) {
  private class Piece(val samples: ShortArray, val loudness: Float)

  private val size = sampleRate / 100
  private val minSkip = size / 4
  private val maxSkip = size * 3 / 2
  private val waiting = ArrayDeque<Piece>()

  /** The next samples to send, in one row. */
  private val row = ShortArray(maxSkip + 2 * size)
  private var filled = 0

  /** Pieces of silence sent since the last sound. At the start: enough, so that only the moment before the first word is kept. */
  private var silence = KEEP_AFTER
  private var quietest = Float.MAX_VALUE

  /** Samples still to be left out to keep the speed. */
  private var owed = 0f

  /** Takes the newest [live] piece. When [sending], puts the piece whose turn it is in its place. */
  fun pass(live: ShortArray, sending: Boolean) {
    if (sending && waiting.isEmpty() && filled == 0) return
    val loudness = loudness(live)
    if (loudness > 1f) quietest = minOf(quietest, loudness)
    waiting += Piece(live.copyOf(), loudness)
    if (!sending) {
      if (waiting.size > MAX_PIECES) waiting.removeFirst()
      return
    }
    while (filled + size <= row.size) {
      val next = next() ?: break
      next.samples.copyInto(row, filled)
      filled += size
    }
    if (filled < size) {
      // Caught up: the rest, and the live sound from here on.
      val rest = filled
      live.copyInto(live, rest, rest, size)
      row.copyInto(live, 0, 0, rest)
      filled = 0
      return
    }
    owed += size * (SPEED - 1)
    val skip = if (owed >= minSkip && filled >= maxSkip + size) bestSkip() else 0
    if (skip == 0) {
      row.copyInto(live, 0, 0, size)
    } else {
      for (i in 0 until size) {
        val part = (1 - cos(PI * i / size)).toFloat() / 2
        live[i] = (row[i] * (1 - part) + row[i + skip] * part).toInt().toShort()
      }
      owed -= skip
    }
    row.copyInto(row, 0, skip + size, filled)
    filled -= skip + size
  }

  /** Everything that still waits, for another use. */
  fun takeAll(): List<ShortArray> = waiting.map { it.samples }.also { waiting.clear() }

  /** The next piece worth sending: of a silence only its beginning and end. */
  private fun next(): Piece? {
    val limit = (quietest * 4).coerceIn(120f, 600f)
    while (true) {
      val piece = waiting.removeFirstOrNull() ?: return null
      if (piece.loudness >= limit) {
        silence = 0
        return piece
      }
      if (++silence <= KEEP_AFTER || (0 until minOf(KEEP_BEFORE, waiting.size)).any { waiting[it].loudness >= limit }) return piece
    }
  }

  /** How far to jump so that the sound goes on where it is most like here: whole swings of the voice, so its pitch stays. */
  private fun bestSkip(): Int {
    var best = minSkip
    var bestLikeness = Float.NEGATIVE_INFINITY
    for (skip in minSkip..maxSkip step 2) {
      var product = 0f
      var power = 1f
      for (i in 0 until size step 4) {
        val there = row[i + skip].toFloat()
        product += row[i] * there
        power += there * there
      }
      val likeness = product / sqrt(power)
      if (likeness > bestLikeness) {
        bestLikeness = likeness
        best = skip
      }
    }
    return best
  }

  private companion object {
    const val SPEED = 1.5f
    const val KEEP_AFTER = 10
    const val KEEP_BEFORE = 15
    const val MAX_PIECES = 3_000 // half a minute
  }
}

/** The effective strength of a sound, 0 to 32768. */
fun loudness(samples: ShortArray): Float {
  var sum = 0f
  for (s in samples) sum += s.toFloat() * s
  return sqrt(sum / samples.size.coerceAtLeast(1))
}
