package app.coco.assistant.call

import app.coco.assistant.data.CallEvent

/** Why there is no call, or not any more. The card has the words for it (ui/ProblemView.kt). */
sealed interface Problem {
  /** The ChatGPT plan's voice time is used up, [until] then if that is known (milliseconds). */
  data class Limit(val until: Long?) : Problem
  data object ChatGpt : Problem
  data object SignIn : Problem
  data object Microphone : Problem
  data object MicrophoneBusy : Problem
  data object Offline : Problem
  data object Lost : Problem
  data object Failed : Problem

  companion object {
    fun of(event: CallEvent.Failed) = when (event.reason) {
      CallEvent.Reason.Limit -> Limit(event.until)
      CallEvent.Reason.Login -> ChatGpt
      CallEvent.Reason.Dictation, CallEvent.Reason.Failed -> Failed
    }
  }
}

/** Another app holds the microphone. */
class MicrophoneBusy : Exception()
