package app.coco.calendar.core

import app.coco.core.alarm.AlarmStyle
import app.coco.core.ui.timeOfDay

/** An alert in words. */
object AlertText {
  /** An all-day alert as days before the first day and the time of day. */
  fun daysBefore(before: Int): Int = if (before > 0) (before + 1439) / 1440 else 0

  fun timeOfDayOf(before: Int): Int = daysBefore(before) * 1440 - before

  fun allDayBefore(days: Int, minute: Int): Int = days * 1440 - minute

  fun whenText(before: Int, allDay: Boolean, use24Hour: Boolean): String {
    if (allDay) {
      val days = daysBefore(before)
      val day = when {
        before < -1439 -> "The day after"
        days == 0 -> "The same day"
        days % 7 == 0 -> "${count(days / 7, "week")} before"
        else -> "${count(days, "day")} before"
      }
      return "$day at ${timeOfDay(Math.floorMod(timeOfDayOf(before), 1440), use24Hour)}"
    }
    return when {
      before == 0 -> "At the time"
      before < 0 -> "${span(-before)} after"
      else -> "${span(before)} before"
    }
  }

  private fun span(minutes: Int): String = when {
    minutes % 10080 == 0 -> count(minutes / 10080, "week")
    minutes % 1440 == 0 -> count(minutes / 1440, "day")
    minutes % 60 == 0 -> count(minutes / 60, "hour")
    minutes > 60 && minutes < 1440 -> "${count(minutes / 60, "hour")} ${minutes % 60} min"
    else -> count(minutes, "minute")
  }

  private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

  fun style(style: AlarmStyle) = when (style) {
    AlarmStyle.NOTIFICATION -> "Notification"
    AlarmStyle.NAG -> "Nagging"
    AlarmStyle.ALARM -> "Alarm"
  }

  fun of(alert: Alert, allDay: Boolean, use24Hour: Boolean) = "${whenText(alert.before, allDay, use24Hour)} · ${style(alert.style)}"
}
