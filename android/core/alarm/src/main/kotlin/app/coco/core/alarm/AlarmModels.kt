package app.coco.core.alarm

import android.content.Intent

/** A thing that rings from [dueAt] until [until] (then it is over by itself, unless it was snoozed: [AlarmState.holdUntil]). [key] names it for good, on this phone. */
data class DueAlarm(val key: String, val dueAt: Long, val until: Long, val rule: AlarmRule)

/** What is due now, and when the next thing after that comes due (null: nothing is coming). */
data class AlarmFeed(val due: List<DueAlarm>, val nextDueAt: Long?)

/** What this phone has done about a due thing. Never synced. [snoozedUntil] stays after the ring it asked for. */
data class AlarmState(val key: String, val rings: Int, val lastRingAt: Long, val snoozedUntil: Long? = null, val dismissed: Boolean = false) {
  /** Snoozed, and not rung since. */
  val snoozing: Boolean get() = !dismissed && snoozedUntil != null && lastRingAt < snoozedUntil

  /** A snoozed thing lasts until this, however soon it would have been over; 0 when it never was snoozed. */
  val holdUntil: Long get() = if (dismissed || snoozedUntil == null) 0 else snoozedUntil + SNOOZE_HOLD_MS

  private companion object {
    /** How long a thing still rings after its snooze ended. */
    const val SNOOZE_HOLD_MS = 30 * 60_000L
  }
}

/** A button. The ids [SNOOZE] and [DISMISS] are the engine's own; any other goes to [AlarmSource.onAction]. */
data class AlarmAction(val id: String, val label: String) {
  companion object {
    /** Silent for the rule's snooze time. Every reminder has this button by itself. */
    const val SNOOZE = "snooze"

    /** Never rings again for the same key. */
    const val DISMISS = "dismiss"

    val Dismiss = AlarmAction(DISMISS, "Dismiss")
  }
}

/** How a due thing is shown, in its notification and on the full-screen alarm. */
data class AlarmContent(
  val title: String,
  val text: String,
  /** ARGB. */
  val color: Int,
  /** Tapping the notification opens this. */
  val open: Intent,
  /** The thing's buttons, the main one first; the engine puts Snooze after it. A notification has room for two. */
  val actions: List<AlarmAction>,
  /** The time shown with it; null shows none (an all-day event). */
  val at: Long? = null,
  /** Shown on the [color]; the notification icon when null. */
  val emoji: String? = null,
  /** Over it on the full-screen alarm, instead of the app's ([AlarmApp.heading]). */
  val heading: String? = null,
  /** The app it is rung for, whose name and icons its notification has; null for the ringing app's own. */
  val rungFor: RungFor? = null,
)

/** What an app tells the engine. Called on a worker thread, one refresh at a time. */
interface AlarmSource {
  /** Before anything else in a refresh: the app's own bookkeeping, like writing down what went by unanswered. */
  suspend fun prepare(now: Long) = Unit

  suspend fun feed(now: Long): AlarmFeed

  /**
   * A snoozed thing that [feed] no longer lists, however long ago it was over. Null when it was deleted, moved or
   * answered: then it does not ring again.
   */
  suspend fun find(key: String, now: Long): DueAlarm?

  /** Null when the thing is gone. */
  suspend fun content(key: String): AlarmContent?

  /** One of the app's own buttons ([AlarmContent.actions]) was tapped. The engine looks at everything again afterwards. */
  suspend fun onAction(key: String, actionId: String)

  /** After the reminders: the app's other time-based notices. Returns when it wants to be called again, if ever. */
  suspend fun extras(now: Long): Long? = null
}
