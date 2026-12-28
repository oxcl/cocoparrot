package app.coco.core.ui

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The times offered to send something later. */
class LaterTimesTest {
  private fun at(text: String) = LocalDateTime.parse(text).atZone(ZoneId.of("Europe/Berlin"))
  private fun names(now: String) = laterTimes(at(now)).map { it.first }

  @Test fun onlyWhatIsStillToCome_soonestFirst() {
    assertEquals(listOf("This afternoon", "This evening", "Tomorrow morning", "Tomorrow afternoon", "Monday morning"), names("2026-12-29T09:00"))
    assertEquals(listOf("Tomorrow morning", "Tomorrow afternoon", "Monday morning"), names("2026-12-29T21:30"))
    assertEquals(listOf("This morning", "Monday morning"), names("2026-12-29T01:30"))
    for (hour in 0..23) for (day in 21..27) {
      val now = at("2026-12-%02dT%02d:59".format(day, hour))
      val times = laterTimes(now).map { it.second }
      assertTrue("$now $times", times.isNotEmpty() && times.first() > now && times == times.sorted().distinct())
    }
  }
}
