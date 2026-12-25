package app.coco.birthday.data

import app.coco.core.calendar.CalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DateRemindersTest {
  private val zone = ZoneId.of("Asia/Yerevan")
  private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private fun list(now: String, person: PersonDto, times: ReminderTimes = ReminderTimes(listOf(9, 18), 3)) =
    remindersFor(listOf(person.comingUp(LocalDateTime.parse(now).let { CalDate(it.year, it.monthValue, it.dayOfMonth) })), times, at(now), zone)
  private val ali = PersonDto("p", "Ali", events = listOf(EventDto(BIRTHDAY, month = 12, day = 22, year = 1990)))

  @Test fun everyone_onTheDay_atEachHour() {
    val r = list("2026-12-19T10:00", ali).single()
    assertEquals("Ali · turns 36", r.title.replace('\u00A0', ' '))
    assertEquals("Today · 22 December · 1 Dey", r.text.replace('\u00A0', ' '))
    assertEquals(listOf(at("2026-12-22T09:00") to at("2026-12-22T18:00"), at("2026-12-22T18:00") to at("2026-12-23T00:00")), r.times.map { it.dueAt to it.until })
  }

  @Test fun someoneStarred_aheadToo_withThePlannedPresents() {
    val (ahead, day) = list("2026-12-19T10:00", ali.copy(starred = true, presents = listOf("a scarf", "tea")))
    assertEquals("In 3 days · 22 December · 1 Dey · Planned presents: a scarf, tea", ahead.text.replace('\u00A0', ' '))
    assertEquals(at("2026-12-19T09:00"), ahead.times.first().dueAt) // it rings until 18:00, so it is still there
    assertEquals(at("2026-12-22T09:00"), day.times.first().dueAt)
    assertEquals(1, list("2026-12-19T19:00", ali.copy(starred = true)).first().times.size)
    assertEquals(1, list("2026-12-20T10:00", ali.copy(starred = true)).size)
    assertEquals(1, list("2026-12-19T10:00", ali.copy(starred = true), ReminderTimes(listOf(9), 0)).size)
  }

  @Test fun whatIsFarAway_waits_andAnniversariesSayWhatTheyAre() {
    assertEquals(0, list("2026-06-01T10:00", ali).size)
    assertEquals("Ali: Anniversary · 6 years", list("2026-05-30T10:00", ali.copy(events = listOf(EventDto(ANNIVERSARY, month = 6, day = 1, year = 2020)))).single().title.replace('\u00A0', ' '))
  }
}
