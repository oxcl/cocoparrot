package app.coco.assistant.call

import app.coco.assistant.voice.Line

enum class Phase { Connecting, Live, Ended }

/** Why there is no call, or not any more. The card has the words for it (ui/ProblemView.kt). */
sealed interface Problem {
  /** The ChatGPT plan's voice time is used up, [until] then if that is known (ms). */
  data class Limit(val until: Long?) : Problem

  /** No live model is set up in Coco Cloud, and [why] if that is known. */
  data class NoModel(val why: String?) : Problem
  data object Microphone : Problem
  data object MicrophoneBusy : Problem
  data object Offline : Problem
  data object Lost : Problem

  /** [why] in OpenAI's or Android's words. */
  data class Failed(val why: String?) : Problem
}

/** What the assistant's card shows. */
data class CallState(
  val phase: Phase = Phase.Connecting,
  /** What was said, oldest first. */
  val lines: List<Line> = emptyList(),
  val muted: Boolean = false,
  /** The helper is busy with something. */
  val working: Boolean = false,
  val problem: Problem? = null,
  /** The user has said goodbye: the card closes. */
  val over: Boolean = false,
) {
  /** The first problem stays: what comes after it is only its consequence. */
  fun ended(problem: Problem? = null) = copy(phase = Phase.Ended, working = false, problem = this.problem ?: problem)
}
