package app.coco.dialer.ui

import app.coco.dialer.data.CallKind
import app.coco.dialer.data.LoggedCall

/** "0:07", "12:30", "1:02:03". */
fun lengthText(seconds: Long): String {
  val (h, m, s) = Triple(seconds / 3600, seconds / 60 % 60, seconds % 60)
  return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** What became of a call. */
fun kindText(call: LoggedCall): String = when (call.kind) {
  CallKind.Incoming -> "Incoming"
  CallKind.Outgoing -> if (call.seconds == 0L) "No answer" else "Outgoing"
  CallKind.Missed -> "Missed"
  CallKind.Rejected -> "Declined"
  CallKind.Blocked -> "Blocked"
  CallKind.Voicemail -> "Voicemail"
} + if (call.seconds > 0) ", ${durationText(call.seconds)}" else ""

/** "40 s", "12 min", "1 h 5 min": how long a call was. */
private fun durationText(seconds: Long): String = when {
  seconds < 60 -> "$seconds s"
  seconds < 3600 -> "${seconds / 60} min"
  else -> "${seconds / 3600} h ${seconds / 60 % 60} min"
}
