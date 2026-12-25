package app.coco.core.alarm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How a reminder makes itself heard (docs/SHARED.md §11). [wire] is its name in the APIs. */
@Serializable
enum class AlarmStyle(val wire: String) {
  /** One notification. */
  @SerialName("notification") NOTIFICATION("notification"),

  /** A notification that is posted again until it is answered. */
  @SerialName("nag") NAG("nag"),

  /** Like a clock alarm: through silent mode, over the lock screen, until it is answered. */
  @SerialName("alarm") ALARM("alarm");

  companion object {
    fun of(wire: String?): AlarmStyle? = entries.firstOrNull { it.wire == wire }
  }
}

/** How a thing rings: again every [nagEveryMin], at most [nagMax] more times ([AlarmStyle.NOTIFICATION] never repeats). */
@Serializable
data class AlarmRule(
  val style: AlarmStyle,
  val snoozeMin: Int = 10,
  val nagEveryMin: Int = 10,
  val nagMax: Int = 6,
) {
  companion object {
    val SNOOZE_MIN = 1..240
    val NAG_EVERY_MIN = 1..240
    val NAG_MAX = 0..50
  }
}
