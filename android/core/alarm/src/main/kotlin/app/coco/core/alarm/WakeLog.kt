package app.coco.core.alarm

import android.content.Context

/** Whether the phone wakes the app when it asked for it: some phones put an app to sleep and drop its alarms, and say nothing. */
internal object WakeLog {
  /** The app was to look at its alarms at [due], and did at [at]. */
  data class Wake(val due: Long, val at: Long) {
    val late: Boolean get() = at - due > LATE_MS
  }

  private const val LATE_MS = 3 * 60_000L

  private fun prefs(context: Context) = context.getSharedPreferences("alarm-wake", Context.MODE_PRIVATE)

  fun expect(context: Context, at: Long?) = prefs(context).edit().putLong("next", at ?: 0).apply()

  fun woke(context: Context, now: Long) {
    val due = prefs(context).getLong("next", 0)
    if (due != 0L && now >= due) prefs(context).edit().putLong("next", 0).putLong("due", due).putLong("at", now).apply()
  }

  /** The last time; null when there was none yet. */
  fun last(context: Context): Wake? = prefs(context).run { getLong("due", 0).takeIf { it != 0L }?.let { Wake(it, getLong("at", 0)) } }
}
