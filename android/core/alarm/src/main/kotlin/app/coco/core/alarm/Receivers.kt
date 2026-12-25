package app.coco.core.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Job

/** Keeps the process alive until [job] is done. */
private fun BroadcastReceiver.holdFor(job: Job) {
  val pending = goAsync()
  job.invokeOnCompletion { pending?.finish() }
}

/** The exact alarm went off, or the clock or time zone changed, or the phone or the app started anew: look at what is due. */
class AlarmWakeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) = holdFor(CocoAlarms.requestRefresh())
}

/** The buttons of a reminder's notification: the thing's key and the button's id are in the intent's data. */
class AlarmActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val data = intent.data ?: return
    holdFor(CocoAlarms.requestAnswer(data.schemeSpecificPart ?: return, data.fragment ?: return))
  }
}
