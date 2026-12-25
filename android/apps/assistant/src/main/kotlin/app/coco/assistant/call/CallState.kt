package app.coco.assistant.call

import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Role

enum class Phase { Live, Ended }

/** What the assistant's card shows. */
data class CallState(
  val phase: Phase = Phase.Live,
  /** What was said, oldest first. */
  val turns: List<Turn> = emptyList(),
  val muted: Boolean = false,
  /** Coco has paused by itself, over another app, and hears nothing until the user taps its bar. */
  val resting: Boolean = false,
  /** How many sentences the server hasn't finished with. Not all of them are for Coco. */
  val asked: Int = 0,
  /** The text model is busy with something. */
  val working: Boolean = false,
  val speaking: Boolean = false,
  val note: Note? = null,
  val problem: Problem? = null,
  /** The user has said goodbye: the card closes. */
  val over: Boolean = false,
) {
  /** [live]: they are still speaking. */
  data class Turn(val role: Role, val text: String, val live: Boolean = false)

  enum class Note {
    /** The phone had no voice for the last answer's language. */
    NoVoice,

    /** What was said last got lost. */
    Again,
  }

  fun after(event: CallEvent): CallState = when (event) {
    is CallEvent.Do, CallEvent.Ignored, CallEvent.Stop -> this
    CallEvent.Working -> copy(working = true)
    is CallEvent.Unfinished -> turn(Role.User) { Turn(Role.User, event.text, live = true) }
    is CallEvent.Speaking -> copy(working = false).turn(event.role) { Turn(event.role, listOfNotNull(it?.text, event.text).joinToString(" "), live = true) }
    is CallEvent.Said -> copy(note = null).turn(event.role) { Turn(event.role, event.text) }
    is CallEvent.Failed -> Problem.of(event)?.let(::ended) ?: copy(note = Note.Again)
  }

  /** The first problem stays: what comes after it is only its consequence. */
  fun ended(problem: Problem? = null) =
    copy(phase = Phase.Ended, resting = false, asked = 0, working = false, speaking = false, note = null, turns = turns.map { it.copy(live = false) }, problem = this.problem ?: problem)

  /** Both can speak at once, so each side's running turn grows where it began. */
  private fun turn(role: Role, change: (Turn?) -> Turn): CallState {
    val at = turns.indexOfLast { it.live && it.role == role }
    val new = change(turns.getOrNull(at))
    return copy(turns = if (at >= 0) turns.toMutableList().also { it[at] = new } else turns + new)
  }
}
