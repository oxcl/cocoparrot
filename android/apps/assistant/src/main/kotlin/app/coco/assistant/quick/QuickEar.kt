package app.coco.assistant.quick

import app.coco.assistant.voice.PIECE
import app.coco.assistant.voice.RATE
import app.coco.assistant.voice.Speech
import java.util.concurrent.LinkedBlockingQueue

/**
 * Writes down what the microphone hears while it is said. The model only knows whole sounds, but is quick: it reads the sentence again
 * and again as it grows. What came while it wasn't loaded yet is made up for. [onText] gets all that was said so far.
 */
class QuickEar(private val onText: (String) -> Unit) {
  private val coming = LinkedBlockingQueue<ShortArray>()
  private var at = 0L
  private val speech = Speech { at }

  /** The pieces just before the first loud one: a word often begins softly. */
  private val lead = ArrayDeque<ShortArray>()
  private var sentence: Mel? = null
  private var length = 0
  private var louds = 0
  private var said = ""

  fun hear(piece: ShortArray) = coming.put(piece)

  /** Until the thread is interrupted. */
  fun run(reader: Reader) {
    while (true) {
      val pieces = arrayListOf(coming.take())
      // Not for every piece: some come while it reads anyway.
      while (pieces.size < EVERY) pieces += coming.take()
      coming.drainTo(pieces)
      for (piece in pieces) if (take(piece, reader)) finish(reader)
      sentence?.let { if (louds >= WORD) onText(join(said, reader.read(it))) }
    }
  }

  /** Whether the sentence is over with it. */
  private fun take(piece: ShortArray, reader: Reader): Boolean {
    at += PIECE_MS
    speech.hear(piece)
    val loud = speech.quiet == 0L
    var now = sentence
    if (now == null) {
      lead += piece
      if (lead.size > LEAD) lead.removeFirst()
      if (!loud) return false
      now = reader.sound().also { sentence = it }
      lead.forEach(now::add)
      length = lead.size
      louds = 1
      lead.clear()
      return false
    }
    now.add(piece)
    length++
    if (loud) louds++
    return length >= LONGEST || speech.quiet >= if (length < LONG) PAUSE_MS else BREATH_MS
  }

  private fun finish(reader: Reader) {
    val now = sentence ?: return
    if (louds >= WORD) {
      said = join(said, reader.read(now))
      onText(said)
    }
    sentence = null
  }

  private fun join(a: String, b: String) = "$a $b".trim()

  private companion object {
    const val PIECE_MS = 1000L * PIECE / RATE
    const val EVERY = 6
    const val LEAD = 30

    /** Shorter sounds are no word. */
    const val WORD = 8
    const val PAUSE_MS = 600L

    // The model takes 15 seconds at most.
    const val LONG = 900
    const val BREATH_MS = 120L
    const val LONGEST = 1_450
  }
}

/** "Turn on the flashlight": whether it should be on; null if nothing of the kind was said. */
fun flashlight(said: String): Boolean? {
  val words = words(said)
  val light = "flashlight" in words || "torch" in words || words.zipWithNext().any { it == "flash" to "light" }
  if (!light || words.size > 8 || words.any { it in NOT }) return null
  return if ("on" in words) true else if ("off" in words) false else null
}

/** Without capitals and marks. */
fun words(said: String): List<String> = said.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

private val NOT = setOf("don't", "dont", "not", "never")
