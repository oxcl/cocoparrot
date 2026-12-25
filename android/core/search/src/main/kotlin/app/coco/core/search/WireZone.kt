package app.coco.core.search

import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The zone as `tz` says it: an IANA name. A bare offset ("+03:30", "GMT+03:30") isn't one, so it goes as the
 * `Etc/GMT` zone of its whole hours.
 */
internal fun ZoneId.wireName(): String {
  val offset = normalized() as? ZoneOffset
    ?: id.removePrefix("GMT").removePrefix("UTC").takeIf { it.startsWith("+") || it.startsWith("-") }?.let(ZoneOffset::of)
    ?: return id
  // Etc/GMT names count the other way: UTC+3 is Etc/GMT-3.
  val hours = offset.totalSeconds / 3600
  return if (hours == 0) "UTC" else "Etc/GMT" + if (hours > 0) "-$hours" else "+${-hours}"
}
