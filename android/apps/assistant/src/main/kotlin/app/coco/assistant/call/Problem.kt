package app.coco.assistant.call

import app.coco.assistant.data.CallEvent

/** Why there is no conversation, or not any more. The card has the words for it (ui/ProblemView.kt). */
sealed interface Problem {
  /** The ChatGPT plan is used up, [until] then if that is known (milliseconds). */
  data class Limit(val until: Long?) : Problem
  data object ChatGpt : Problem
  data object SignIn : Problem
  data object Microphone : Problem
  data object MicrophoneBusy : Problem
  data object Offline : Problem
  data object Failed : Problem

  companion object {
    /** What ends the conversation; null for what only this one sentence suffers from. */
    fun of(event: CallEvent.Failed): Problem? = when (event.reason) {
      CallEvent.Reason.Limit -> Limit(event.until)
      CallEvent.Reason.Login -> ChatGpt
      CallEvent.Reason.Unheard, CallEvent.Reason.Failed -> null
    }
  }
}

/** Another app holds the microphone. */
class MicrophoneBusy : Exception()
