package app.coco.assistant.voice

import kotlin.math.max
import kotlin.math.min

/** One stretch of speech of the assistant's: its last sound, at [rate]. */
interface Said {
  val rate: Int
  fun last(seconds: Double): ShortArray
}

/** How much of a voice was heard, and how alike the user's it is. */
data class Heard(val seconds: Double, val alikeness: Double)

/**
 * Notices when somebody speaks into what the assistant says, and whether it was only the assistant's own voice.
 *
 * While the assistant speaks, the phone takes its voice out of the sound almost wholly, and with it the likeness of the user's own, so
 * only loudness tells that somebody speaks. Then the assistant pauses, which settles it: its own voice is gone from the microphone
 * a moment later, whoever speaks goes on.
 */
class Into(private val on: Events) {
  interface Events {
    /** For how long nobody has spoken, in ms. */
    val quiet: Long

    /** What the assistant says aloud now, if anything, and whether it holds its tongue meanwhile. */
    val saying: Said?
    val paused: Boolean

    /** What is known of the voice since somebody spoke into it, and whether words were written down. */
    val user: Heard?
    val words: Boolean

    /** Somebody speaks meanwhile. */
    fun spokenInto()

    /** It wasn't the assistant's own voice. So many pieces of what is given back now are from after the pause. */
    fun somebody(since: Int)

    /** It is the user. */
    fun interrupted()

    /** It was nothing. */
    fun nobody()
  }

  private class Paused(var pieces: Int = 0, var loud: Int = 0)

  /** How loud the user is. */
  private var usual = 1500.0

  /** How loud the last pieces were, while the assistant speaks, and those pieces. */
  private val last = ArrayDeque<Double>()
  private val held = ArrayDeque<ShortArray>()

  /** So many pieces ago the sounds were compared, and it was its own voice; so many comparisons since said otherwise. */
  private var compared = 0
  private var alike = FAR
  private var others = 0

  /** Since it paused, while it isn't known whether that was for itself. */
  private var pause: Paused? = null

  /** What somebody spoke into, and whether it is known who that was. */
  private var answer: Said? = null
  private var settled = false

  /** Takes a piece of 10 ms and gives back what is to be listened to: nothing if only the assistant speaks. */
  fun hear(piece: ShortArray): List<ShortArray>? {
    if (onlyIt(piece)) return null
    return (held + listOf(piece)).also { held.clear() }
  }

  private fun onlyIt(piece: ShortArray): Boolean {
    val now = on.saying
    val loudness = loud(piece)
    if (now == null) {
      if (loudness > 150) usual += (loudness - usual) * 0.005
      last.clear()
      pause = null
      // The user may have begun just before it was over.
      while (held.size > AMONG_PIECES) held.removeFirst()
      return false
    }
    // It went on after somebody else had spoken.
    if (answer === now && !settled && !on.paused) answer = null
    pause?.let { if (answer === now) return wasItself(it, piece, loudness) }
    if (answer !== now) {
      listenInto(now, piece, loudness)
      return true
    }
    if (!settled) {
      val heard = on.user
      if (heard != null && heard.seconds >= SURE_SECONDS && heard.alikeness >= ALIKE) {
        settled = true
        on.interrupted()
      } else if (on.quiet > NOBODY_MS && !on.words) {
        answer = null
        on.nobody()
      }
    }
    return false
  }

  /** While it speaks: pauses it if somebody else does too. */
  private fun listenInto(now: Said, piece: ShortArray, loudness: Double) {
    last.addLast(loudness)
    if (last.size > AMONG_PIECES) last.removeFirst()
    held.addLast(piece)
    if (held.size > HELD_PIECES) held.removeFirst()
    compared++
    alike++
    val least = min(LOUD_MOST, max(LOUD_LEAST, usual * LOUD_SHARE))
    if (last.count { it >= least } < LOUD_PIECES || compared < COMPARED_EVERY) return
    compared = 0
    val heard = held.takeLast(COMPARED_PIECES).join()
    if (isSame(alikeSounds(heard, now.last(heard.size / RATE.toDouble() + LATEST_SECONDS), now.rate))) {
      alike = 0
      others = 0
      return
    }
    if (++others < DOUBT_TIMES && alike < DOUBT_PIECES) return
    others = 0
    answer = now
    settled = false
    last.clear()
    pause = Paused()
    on.spokenInto()
  }

  /** After it paused: whether it had only heard itself, or that isn't known yet. */
  private fun wasItself(paused: Paused, piece: ShortArray, loudness: Double): Boolean {
    if (++paused.pieces > GONE_PIECES && loudness >= HEARD_LEAST) paused.loud++
    val heard = paused.loud >= HEARD_PIECES
    if (!heard && paused.pieces < SETTLED_PIECES) {
      held.addLast(piece)
      return true
    }
    pause = null
    if (!heard && alike < DOUBT_PIECES) {
      held.clear()
      answer = null
      on.nobody()
      return true
    }
    // Somebody, or a word so short that it was over by then.
    on.somebody(paused.pieces)
    return false
  }

  // Pieces are 10 ms.
  private companion object {
    const val FAR = Int.MAX_VALUE / 2

    /** Somebody speaks when so many pieces among the last ones are this loud beside the user's usual loudness. */
    const val LOUD_PIECES = 10
    const val AMONG_PIECES = 20
    const val LOUD_SHARE = 0.4
    const val LOUD_LEAST = 350.0
    const val LOUD_MOST = 900.0

    /** Its own voice, where the phone leaves something of it, is told by its sound: from so many pieces, again after so many. */
    const val COMPARED_PIECES = 30
    const val COMPARED_EVERY = 5

    /** After it sounded like its own voice that recently, so many comparisons in a row have to say otherwise. */
    const val DOUBT_PIECES = 40
    const val DOUBT_TIMES = 3

    /** From and to so many pieces after the pause, so many have to be this loud for somebody to be speaking. */
    const val GONE_PIECES = 25
    const val SETTLED_PIECES = 50
    const val HEARD_PIECES = 5
    const val HEARD_LEAST = 150.0

    /** When somebody speaks into it, so much of what was before is listened to. */
    const val HELD_PIECES = 50

    /** It goes on if nobody says anything for this long. */
    const val NOBODY_MS = 900L

    /** So much of the user's voice is enough to stop it for good. */
    const val SURE_SECONDS = 0.6
  }
}
