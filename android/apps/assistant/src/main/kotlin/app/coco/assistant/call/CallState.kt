package app.coco.assistant.call

import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Role

enum class Phase { Connecting, Live, Ended }

/** The simple voice ([SimpleVoice]): what it does right now, and until when the voice model isn't available, if that is why. */
data class Simple(
  val until: Long? = null,
  val step: Step = Step.Listening,
  val note: Note? = null,
) {
  enum class Note {
    /** The phone had no voice for the last answer's language. */
    NoVoice,

    /** What was said last got lost. */
    Again,
  }

  enum class Step { Listening, Thinking, Speaking }
}

/** What the assistant's card shows. */
data class CallState(
  val phase: Phase = Phase.Connecting,
  /** What was said, oldest first. */
  val turns: List<Turn> = emptyList(),
  val muted: Boolean = false,
  /** Coco has paused by itself, over another app, and hears nothing until the user taps its bar. */
  val resting: Boolean = false,
  /** The text model is busy with something. */
  val working: Boolean = false,
  /** The user has asked for the answer now: nothing more is heard until it has come. */
  val answering: Boolean = false,
  val problem: Problem? = null,
  /** Set while the simple voice stands in for the voice model. */
  val simple: Simple? = null,
  /** The user has said goodbye: the card closes. */
  val over: Boolean = false,
) {
  /** [live]: they are still speaking. */
  data class Turn(val role: Role, val text: String, val live: Boolean = false)

  fun after(event: CallEvent): CallState = when (event) {
    is CallEvent.Answer, is CallEvent.Do -> this
    is CallEvent.Mood -> copy(working = event.working)
    is CallEvent.Speaking -> turn(event.role) { Turn(event.role, ((it?.text ?: "") + event.text).trimStart(), live = true) }
    is CallEvent.Said -> turn(event.role) { Turn(event.role, event.text.trim().ifEmpty { it?.text ?: "" }) }
    is CallEvent.Failed -> ended(Problem.of(event))
  }

  /** The first problem stays: what comes after it is only its consequence. */
  fun ended(problem: Problem? = null) = copy(phase = Phase.Ended, simple = null, answering = false, resting = false, working = false, turns = turns.map { it.copy(live = false) }, problem = this.problem ?: problem)

  /** Both can speak at once, so each side's running turn grows where it began. */
  private fun turn(role: Role, change: (Turn?) -> Turn): CallState {
    val at = turns.indexOfLast { it.live && it.role == role }
    val new = change(turns.getOrNull(at))
    return copy(turns = if (at >= 0) turns.toMutableList().also { it[at] = new } else if (new.text.isEmpty()) turns else turns + new)
  }
}
