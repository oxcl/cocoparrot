package app.coco.assistant.instant

/**
 * Decides when a phrase was really said, from what a model makes of the sentence so far. A long phrase counts at once, often
 * before its last sound has ended. A short one could be the beginning of something else ("flashlight … off") and waits until
 * nothing follows.
 */
class Spotter(private val phrases: Set<String>) {
  private var before = ""
  private var same = 0
  private val loudness = ArrayDeque<Float>()

  /** What was heard up to now, after each piece of [PIECE_MS], and how loud that piece was. Returns the phrase once it is certain. */
  fun hear(sentence: String, loud: Float): String? {
    loudness += loud
    if (loudness.size > REMEMBERED) loudness.removeFirst()
    same = if (sentence == before) same + 1 else 0
    before = sentence
    if (sentence !in phrases) return null
    val certain = if (sentence.count { it == ' ' } >= 2) same >= LONG else same >= SHORT && quiet()
    return if (certain) sentence.also { forget() } else null
  }

  /** The next sentence begins. */
  fun forget() {
    before = ""
    same = 0
  }

  private fun quiet(): Boolean {
    val loudest = loudness.max()
    return loudness.takeLast(QUIET).all { it <= 0.12f * loudest }
  }

  companion object {
    const val PIECE_MS = 50
    private const val LONG = 2
    private const val SHORT = 6
    private const val QUIET = 5
    private const val REMEMBERED = 60
  }
}
