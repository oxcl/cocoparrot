package app.coco.core.handover

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/** What the two sides of [AppLink] write and read. */
val LinkJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/** Something an app wants to be reminded of, at each of its [times]. The app owns it: Calendar only rings, and says which button was tapped. */
@Serializable
data class AppReminder(
  /** Unique in the app. With a time's `dueAt` it names one ring for good. */
  val id: String,
  val title: String,
  val text: String,
  /** `#rrggbb`. */
  val color: String,
  val emoji: String? = null,
  /** Over it on the full-screen alarm: "Time for your pills". */
  val heading: String,
  val rule: AlarmRule,
  /** At night it rings as a loud alarm, whatever [rule] says. */
  val nightAlarm: Boolean = false,
  /** The app's own, the main one first; Snooze comes by itself. None: a plain Dismiss, of which the app hears nothing. */
  val buttons: List<AppButton> = emptyList(),
  /** Oldest first. */
  val times: List<AppTime>,
  val restart: Restart? = null,
) {
  val canBeLoud get() = nightAlarm || rule.style == AlarmStyle.ALARM

  fun ruleAt(time: Long, zone: ZoneId): AlarmRule = if (nightAlarm && isNight(time, zone)) rule.copy(style = AlarmStyle.ALARM) else rule

  /**
   * What is left once [a] was answered, until the app itself says what comes next. With a [restart] the later times move:
   * "6 hours after the last one" must not ring early because the app slept.
   */
  fun after(a: AppAnswer): AppReminder {
    if (restart == null || restart.button != a.button) return copy(times = times.filter { it.dueAt != a.dueAt })
    val (later, others) = times.filter { it.dueAt != a.dueAt }.partition { it.dueAt > a.dueAt }
    val first = maxOf(a.at + restart.every, a.dueAt + 60_000)
    return copy(times = others + later.mapIndexed { i, t -> (first + i * restart.every).let { AppTime(it, it + t.until - t.dueAt) } })
  }

  companion object {
    /** Night, for [nightAlarm]: from 22:00 until 07:00 local time. */
    fun isNight(time: Long, zone: ZoneId): Boolean = Instant.ofEpochMilli(time).atZone(zone).hour.let { it >= 22 || it < 7 }
  }
}

/** It rings from [dueAt] until [until] (epoch ms); then it is over by itself, unless it was snoozed. */
@Serializable data class AppTime(val dueAt: Long, val until: Long)

@Serializable data class AppButton(val id: String, val label: String)

/** Tapping [button] counts the later times from that moment, [every] ms apart. */
@Serializable data class Restart(val button: String, val every: Long)

/** [button] was tapped [at] this time, for the reminder [id] that was due at [dueAt]. */
@Serializable data class AppAnswer(val id: String, val dueAt: Long, val button: String, val at: Long)

/** App → Calendar, [AppLink.EXCHANGE]: everything the app wants rung from now on, in place of what it said before. */
@Serializable data class Exchange(
  /** The time zone the times were worked out in. */
  val zone: String,
  val reminders: List<AppReminder>,
  /** The answers of the last [Exchanged] that the app has now written down: Calendar forgets them. */
  val received: List<AppAnswer> = emptyList(),
)

/** Calendar → app: [answers] the app hasn't confirmed yet, oldest first. [ready]: the phone allows Calendar all that these reminders need. */
@Serializable data class Exchanged(val answers: List<AppAnswer>, val ready: Boolean)

/** App → Calendar, [AppLink.SNOOZE]: the app's own Snooze button. */
@Serializable data class Snooze(val id: String, val dueAt: Long)
