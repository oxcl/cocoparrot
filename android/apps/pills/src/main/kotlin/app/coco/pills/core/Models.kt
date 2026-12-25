package app.coco.pills.core

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val TAKEN = "taken"
const val SKIPPED = "skipped"
const val MISSED = "missed"

// The API's names of the alarm styles.
const val REMINDER_ALARM = "alarm"
const val REMINDER_NAG = "nag"
const val REMINDER_SINGLE = "single"

const val STOCK_START = "start"
const val STOCK_REFILL = "refill"
const val STOCK_ADJUST = "adjust"

fun reminderStyle(reminder: String): AlarmStyle = when (reminder) {
  REMINDER_NAG -> AlarmStyle.NAG
  REMINDER_SINGLE -> AlarmStyle.NOTIFICATION
  else -> AlarmStyle.ALARM
}

fun reminderName(style: AlarmStyle): String = when (style) {
  AlarmStyle.NAG -> REMINDER_NAG
  AlarmStyle.NOTIFICATION -> REMINDER_SINGLE
  AlarmStyle.ALARM -> REMINDER_ALARM
}

val FORMS = listOf("tablet", "capsule", "liquid", "drops", "sachet", "injection", "other")

/** When a pill is due (docs/pills/API.md "Schedule"). */
@Serializable
sealed interface Schedule {
  /** Every [every] days, weeks or months ([unit] `day`, `week`, `month`) at the clock [times] (`HH:MM`), counted from [start] (`YYYY-MM-DD`). */
  @Serializable @SerialName("calendar")
  data class Calendar(val every: Int, val unit: String, val times: List<String>, val start: String) : Schedule

  /** Every [everyMinutes]; [from] `taken` counts from the last dose taken, `clock` is a fixed grid; [first] is the first dose. */
  @Serializable @SerialName("interval")
  data class Interval(val everyMinutes: Int, val from: String, val first: Long) : Schedule
}

/** A pill, as the server and the phones exchange it. */
@Serializable
data class Pill(
  val id: String,
  val name: String,
  val strength: String = "",
  val form: String = "tablet",
  val doseAmount: Double = 1.0,
  val doseUnit: String = "tablet",
  val color: String = "#3a7bd5",
  /** An emoji shown on the [color]. */
  val icon: String = "💊",
  val notes: String = "",
  val schedule: Schedule,
  /** No dose is due before this; set at creation and whenever the schedule changes. */
  val startAt: Long,
  val reminder: String = REMINDER_ALARM,
  /** From 22:00 to 07:00 a nag or single reminder rings as an alarm. */
  val nightAlarm: Boolean = false,
  val snoozeMin: Int = 10,
  val nagEveryMin: Int = 10,
  val nagMax: Int = 6,
  val missedAfterMin: Int = 120,
  /** Null: a temporary pill, archived when its stock runs out. */
  val restockThreshold: Double? = null,
  val archivedAt: Long? = null,
  val updatedAt: Long,
) {
  val isActive get() = archivedAt == null
  val isOngoing get() = restockThreshold != null

  /** How it reminds, as the shared alarm engine has it. */
  val alarmRule get() = AlarmRule(reminderStyle(reminder), snoozeMin, nagEveryMin, nagMax)
}

/** The record of one answered or missed due time. */
@Serializable
data class Dose(
  val pillId: String,
  val dueAt: Long,
  val status: String,
  val at: Long,
  val amount: Double,
  val updatedAt: Long,
)

@Serializable
data class StockEntry(
  val id: String,
  val pillId: String,
  val kind: String,
  val delta: Double,
  val at: Long,
  val note: String = "",
  val updatedAt: Long,
  val deleted: Boolean = false,
)

/** The records of a pill's doses, by due time. */
typealias DoseRecords = Map<Long, Dose>
