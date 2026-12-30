package app.coco.assistant.quick

import java.util.concurrent.LinkedBlockingQueue

/**
 * Has what the microphone hears written down while it is said. What came while the model wasn't loaded yet is made up for. [onText] gets
 * all that was said so far; the end of it may still change.
 */
class QuickEar(private val onText: (String) -> Unit) {
  private val coming = LinkedBlockingQueue<ShortArray>()

  fun hear(piece: ShortArray) = coming.put(piece)

  /** Until the thread is interrupted. [write]: takes the next sound, and answers all so far. */
  fun run(write: (ShortArray) -> String) {
    while (true) {
      // At once what came while it was busy.
      val pieces = arrayListOf(coming.take())
      coming.drainTo(pieces)
      val sound = ShortArray(pieces.sumOf { it.size })
      var at = 0
      for (piece in pieces) {
        piece.copyInto(sound, at)
        at += piece.size
      }
      onText(write(sound))
    }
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
