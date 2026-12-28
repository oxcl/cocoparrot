package app.coco.core.handover

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/** What the two sides of [AppLink] write and read. */
val LinkJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/** Something an app wants to be reminded of, at each of its [times]. The app owns it: Coco Cloud only rings, and says which button was tapped. */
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
  /** When it begins, for one that comes ahead of something: how long until then goes before [text], as it is when it rings. */
  val begins: Begins? = null,
  /** A link of the app that opens it there; null opens the app. */
  val link: String? = null,
  /** The reminders with the same one are about one thing: a button of any answers all. */
  val thing: String? = null,
  /** The package of the app it looks like, when that is on this phone. */
  val looksLike: String? = null,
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

/** What is left of an app's list once [a] was answered. */
fun List<AppReminder>.after(a: AppAnswer): List<AppReminder> {
  val thing = firstOrNull { it.id == a.id }?.thing
  return map { if (it.id == a.id) it.after(a) else if (thing != null && it.thing == thing) it.copy(times = emptyList()) else it }
}

/** Something begins [at] (epoch ms), or on that day. [waits]: it is to be done, so it doesn't start by itself. */
@Serializable
data class Begins(val at: Long, val allDay: Boolean = false, val waits: Boolean = false) {
  /** "In 10 minutes", "Tomorrow", "Started 20 minutes ago". */
  fun away(now: Long, zone: ZoneId): String {
    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()
    val days = day(at) - day(now)
    if (allDay) return daysAway(days)
    // Rounded up: a second after "10 minutes before" it is still in 10 minutes.
    val minutes = Math.floorDiv(at - now + 59_999, 60_000L)
    return when {
      waits && minutes < -5 -> if (minutes > -60) "${-minutes} minutes ago" else "${count(-minutes / 60, "hour")} ago"
      minutes < -5 -> if (minutes > -60) "Started ${-minutes} minutes ago" else "Started"
      minutes < 1 -> "Now"
      minutes < 60 -> "In ${count(minutes, "minute")}"
      days < 1 || minutes < 6 * 60 -> "In ${count(minutes / 60, "hour")}" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
      else -> daysAway(days)
    }
  }

  private fun daysAway(days: Long) = when {
    days < 0 -> "Started"
    days == 0L -> "Today"
    days == 1L -> "Tomorrow"
    else -> "In $days days"
  }

  private fun count(n: Long, what: String) = "$n $what${if (n == 1L) "" else "s"}"
}

/** It rings from [dueAt] until [until] (epoch ms); then it is over by itself, unless it was snoozed. */
@Serializable data class AppTime(val dueAt: Long, val until: Long)

/** With a [link] it opens that and the reminder is over; the app hears nothing of it. */
@Serializable data class AppButton(val id: String, val label: String, val link: String? = null)

/** Tapping [button] counts the later times from that moment, [every] ms apart. */
@Serializable data class Restart(val button: String, val every: Long)

/** [button] was tapped [at] this time, for the reminder [id] that was due at [dueAt]. */
@Serializable data class AppAnswer(val id: String, val dueAt: Long, val button: String, val at: Long)

/** App → Coco Cloud, [AppLink.EXCHANGE]: everything the app wants rung from now on, in place of what it said before. */
@Serializable data class Exchange(
  /** The time zone the times were worked out in. */
  val zone: String,
  val reminders: List<AppReminder>,
  /** The answers of the last [Exchanged] that the app has now written down: Coco Cloud forgets them. */
  val received: List<AppAnswer> = emptyList(),
)

/** Coco Cloud → app: [answers] the app hasn't confirmed yet, oldest first. [ready]: the phone allows Coco Cloud all that these reminders need. */
@Serializable data class Exchanged(val answers: List<AppAnswer>, val ready: Boolean)

/** App → Coco Cloud, [AppLink.SNOOZE]: the app's own Snooze button. */
@Serializable data class Snooze(val id: String, val dueAt: Long)
