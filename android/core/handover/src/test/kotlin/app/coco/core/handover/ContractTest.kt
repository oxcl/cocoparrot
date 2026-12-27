package app.coco.core.handover

import app.coco.core.alarm.AlarmRule
import app.coco.core.alarm.AlarmStyle
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ContractTest {
  private val hour = 3_600_000L
  private val zone = ZoneId.of("Asia/Yerevan")

  private fun reminder(restart: Restart?) = AppReminder(
    "p", "Cold", "Take 1", "#112233", heading = "Pills", rule = AlarmRule(AlarmStyle.NAG), restart = restart,
    times = listOf(6, 12, 18, 24).map { AppTime(it * hour, (it + 2) * hour) },
  )

  @Test fun anAnswerTakesItsTimeAway() {
    val left = reminder(null).after(AppAnswer("p", 12 * hour, "take", 13 * hour))
    assertEquals(listOf(6L, 18L, 24L), left.times.map { it.dueAt / hour })
  }

  @Test fun takingItLateMovesTheNextOnes_skippingDoesNot() {
    val r = reminder(Restart("take", 6 * hour))
    val left = r.after(AppAnswer("p", 12 * hour, "take", 14 * hour))
    assertEquals(listOf(6L, 20L, 26L), left.times.map { it.dueAt / hour })
    assertEquals(listOf(8L, 22L, 28L), left.times.map { it.until / hour })
    assertEquals(listOf(6L, 18L, 24L), r.after(AppAnswer("p", 12 * hour, "skip", 14 * hour)).times.map { it.dueAt / hour })
  }

  @Test fun nightIsFrom22To7_whereThePhoneIs() {
    fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 25, h, m).atZone(zone).toInstant().toEpochMilli()
    val r = reminder(null).copy(nightAlarm = true)
    assertEquals(
      listOf(AlarmStyle.ALARM, AlarmStyle.NAG, AlarmStyle.NAG, AlarmStyle.ALARM),
      listOf(at(6, 59), at(7, 0), at(21, 59), at(22, 0)).map { r.ruleAt(it, zone).style },
    )
    assertEquals(AlarmStyle.NAG, r.copy(nightAlarm = false).ruleAt(at(23, 0), zone).style)
  }

  @Test fun itSurvivesTheTrip() {
    val e = Exchange("Asia/Yerevan", listOf(reminder(Restart("take", hour))), listOf(AppAnswer("p", 1, "take", 2)))
    assertEquals(e, LinkJson.decodeFromString(Exchange.serializer(), LinkJson.encodeToString(Exchange.serializer(), e)))
  }

  @Test fun saysHowLongUntilItBegins() {
    val zone = ZoneId.of("Europe/Berlin")
    fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()
    val b = Begins(at(24, 15))
    assertEquals("In 10 minutes", b.away(at(24, 14, 50) + 1500, zone))
    assertEquals("In 1 minute", b.away(at(24, 14, 59), zone))
    assertEquals("Now", b.away(at(24, 15), zone))
    assertEquals("Started 20 minutes ago", b.away(at(24, 15, 20), zone))
    assertEquals("20 minutes ago", b.copy(waits = true).away(at(24, 15, 20), zone))
    assertEquals("2 hours ago", b.copy(waits = true).away(at(24, 17), zone))
    assertEquals("In 1 hour 30 min", b.away(at(24, 13, 30), zone))
    assertEquals("Tomorrow", b.away(at(23, 9), zone))
    assertEquals("In 3 days", b.away(at(21, 15), zone))
    assertEquals(listOf("Today", "Tomorrow"), listOf(at(24, 9), at(23, 18)).map { Begins(at(24, 0), allDay = true).away(it, zone) })
  }
}
