package app.coco.pills.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** Runs the cases shared with the Worker (workers/pills/fixtures/schedule.json). */
class TimetableTest {
  private fun ms(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

  private fun pill(o: JsonObject): Pill {
    val s = o["schedule"]!!.jsonObject
    val schedule = if (s["type"]!!.jsonPrimitive.content == "interval") {
      Schedule.Interval(s["everyMinutes"]!!.jsonPrimitive.int, s["from"]!!.jsonPrimitive.content, ms(s["first"]!!.jsonPrimitive.content))
    } else {
      Schedule.Calendar(s["every"]!!.jsonPrimitive.int, s["unit"]!!.jsonPrimitive.content, s["times"]!!.jsonArray.map { it.jsonPrimitive.content }, s["start"]!!.jsonPrimitive.content)
    }
    return Pill(
      id = "p", name = "p", schedule = schedule, startAt = ms(o["startAt"]!!.jsonPrimitive.content),
      archivedAt = o["archivedAt"]?.jsonPrimitive?.content?.takeIf { it != "null" }?.let(::ms),
      missedAfterMin = o["missedAfterMin"]!!.jsonPrimitive.int, updatedAt = 0,
    )
  }

  @Test fun sharedFixtures() {
    val file = File(System.getProperty("coco.fixtures")!!, "schedule.json")
    val cases = Json.parseToJsonElement(file.readText()).jsonObject["cases"]!!.jsonArray
    require(cases.size >= 10)
    for (c in cases.map { it.jsonObject }) {
      val name = c["name"]!!.jsonPrimitive.content
      val zone = ZoneId.of(c["tz"]!!.jsonPrimitive.content)
      val records = c["records"]!!.jsonArray.map { it.jsonObject }.associate {
        val due = ms(it["dueAt"]!!.jsonPrimitive.content)
        due to Dose("p", due, it["status"]!!.jsonPrimitive.content, ms(it["at"]!!.jsonPrimitive.content), 1.0, 0)
      }
      val got = Timetable.occurrences(pill(c["pill"]!!.jsonObject), records, zone, ms(c["now"]!!.jsonPrimitive.content), ms(c["from"]!!.jsonPrimitive.content), ms(c["until"]!!.jsonPrimitive.content))
        .map { "${Instant.ofEpochMilli(it.dueAt)} ${it.state.name.lowercase()}" }
      val want = (c["expect"] as JsonArray).map { it.jsonObject }.map { "${Instant.ofEpochMilli(ms(it["dueAt"]!!.jsonPrimitive.content))} ${it["state"]!!.jsonPrimitive.content}" }
      assertEquals(name, want, got)
    }
  }

  @Test fun wallClockAcrossDaylightSaving() {
    val berlin = ZoneId.of("Europe/Berlin")
    assertEquals(ms("2026-12-20T07:00:00Z"), Timetable.zoned(LocalDate.of(2026, 12, 20), 8, 0, berlin))
    // Shown twice: the earlier one. Skipped: moved forward by the jump.
    assertEquals(ms("2026-10-25T00:30:00Z"), Timetable.zoned(LocalDate.of(2026, 10, 25), 2, 30, berlin))
    assertEquals(ms("2027-03-28T01:30:00Z"), Timetable.zoned(LocalDate.of(2027, 3, 28), 2, 30, berlin))
  }
}
