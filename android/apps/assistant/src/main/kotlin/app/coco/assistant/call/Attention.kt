package app.coco.assistant.call

/**
 * Whether the user is still talking with Coco while they use another app. It is assumed only for a moment after Coco has said
 * or done something, or until one more sentence of theirs stays without an answer: whatever is said later is for someone else.
 */
class Attention(private val now: () -> Long) {
  private var coco = now()
  private var began: Long? = null
  private var ended: Long? = null

  /** Coco has said or done something, or the user has turned to it. */
  @Synchronized fun renew() {
    coco = now()
    began = null
    ended = null
  }

  /** Someone speaks, and has perhaps [finished] a sentence. */
  @Synchronized fun heard(finished: Boolean) {
    if (began == null) began = now()
    if (finished && ended == null) ended = now()
  }

  @Synchronized fun isOver(): Boolean {
    val began = began
    val ended = ended
    return when {
      ended != null -> now() - ended > ANSWER_MS
      began != null -> now() - began > SENTENCE_MS
      else -> now() - coco > SILENCE_MS
    }
  }

  companion object {
    const val SILENCE_MS = 6_000L
    const val ANSWER_MS = 5_000L
    const val SENTENCE_MS = 30_000L
  }
}
