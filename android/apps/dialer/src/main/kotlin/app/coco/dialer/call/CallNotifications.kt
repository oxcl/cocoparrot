package app.coco.dialer.call

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import app.coco.dialer.DialerBrand
import app.coco.dialer.R
import app.coco.dialer.data.PeopleIndex

private const val INCOMING = "incoming"
private const val ONGOING = "ongoing"
private const val INCOMING_ID = 1
private const val ONGOING_ID = 2

/** A call as a notification: one that rings with Answer and Decline, one that is on with the time and End. */
class CallNotifications(private val context: Context) {
  private val manager = context.getSystemService(NotificationManager::class.java)

  fun show(calls: List<OneCall>, people: PeopleIndex?) {
    val ringing = calls.firstOrNull { it.phase == Phase.Ringing || it.phase == Phase.Waiting }
    val ongoing = calls.firstOrNull { it.phase == Phase.Active } ?: calls.firstOrNull { it.phase == Phase.Dialing || it.phase == Phase.Held }
    if (ringing == null) manager.cancel(INCOMING_ID) else manager.notify(INCOMING_ID, incoming(ringing, callerName(ringing, people)))
    if (ongoing == null || ringing != null) manager.cancel(ONGOING_ID) else manager.notify(ONGOING_ID, ongoing(ongoing, callerName(ongoing, people)))
  }

  private fun builder(channel: String) = NotificationCompat.Builder(context, channel)
    .setSmallIcon(R.drawable.ic_stat_call)
    .setColor(DialerBrand.notificationColor)
    .setCategory(NotificationCompat.CATEGORY_CALL)
    .setOngoing(true)
    .setContentIntent(open(CallActivity.intent(context), 0))

  private fun incoming(call: OneCall, name: String) = builder(INCOMING)
    .setStyle(NotificationCompat.CallStyle.forIncomingCall(Person.Builder().setName(name).setImportant(true).build(), send(CallReceiver.DECLINE, call.id), open(CallActivity.intent(context, answer = call.id), call.id)))
    .setContentText(if (name == call.number) "Incoming call" else call.number.ifEmpty { "Incoming call" })
    .setFullScreenIntent(open(CallActivity.intent(context), 0), true)
    .setPriority(NotificationCompat.PRIORITY_MAX)
    .build()

  private fun ongoing(call: OneCall, name: String) = builder(ONGOING)
    .setContentTitle(name)
    .setContentText(phaseText(call))
    .setSilent(true)
    .setWhen(call.since).setShowWhen(call.phase == Phase.Active && call.since > 0).setUsesChronometer(call.phase == Phase.Active && call.since > 0)
    .addAction(0, "End call", send(CallReceiver.END, call.id))
    .build()

  private fun open(intent: Intent, code: Int) = PendingIntent.getActivity(context, code, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  private fun send(action: String, id: Int) =
    PendingIntent.getBroadcast(context, id, Intent(context, CallReceiver::class.java).setAction(action).putExtra(CallReceiver.CALL, id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  companion object {
    val IDS = listOf(INCOMING_ID, ONGOING_ID)

    /** Both are silent: the phone rings by itself. */
    fun createChannels(context: Context) {
      fun channel(id: String, name: String, importance: Int) = NotificationChannel(id, name, importance).apply {
        setSound(null, null)
        enableVibration(false)
        lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
      }
      context.getSystemService(NotificationManager::class.java).createNotificationChannels(
        listOf(channel(INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH), channel(ONGOING, "Current call", NotificationManager.IMPORTANCE_LOW)),
      )
    }
  }
}

/** The buttons of the notification that need no screen. */
class CallReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getIntExtra(CALL, 0)
    when (intent.action) {
      DECLINE -> Calls.decline(id)
      END -> Calls.end(id)
    }
  }

  companion object {
    const val DECLINE = "decline"
    const val END = "end"
    const val CALL = "call"
  }
}

fun callerName(call: OneCall, people: PeopleIndex?): String = when {
  call.conference -> "Conference call"
  else -> people?.byNumber(call.number)?.title ?: call.networkName.ifEmpty { call.number.ifEmpty { "Hidden number" } }
}

fun phaseText(call: OneCall): String = when (call.phase) {
  Phase.Ringing -> "Incoming call"
  Phase.Waiting -> "Another call"
  Phase.ChooseSim -> "Which SIM?"
  Phase.Dialing -> "Calling…"
  Phase.Active -> "Talking"
  Phase.Held -> "On hold"
  Phase.Ended -> call.ending ?: "Call ended"
}
