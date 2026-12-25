package app.coco.core.calendar

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The contract shared with packages/calendar: fixtures/recurrence.json. */
class RecurrenceFixturesTest {
  private val fixtures = Json.parseToJsonElement(File(System.getProperty("coco.fixtures"), "recurrence.json").readText()).jsonObject

  private fun cases(name: String) = fixtures.getValue(name).jsonArray.map { it.jsonObject }.also { assertTrue(name, it.isNotEmpty()) }
  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
  private fun JsonObject.textOrNull(key: String) = get(key)?.takeIf { it != JsonNull }?.jsonPrimitive?.content
  private fun JsonObject.texts(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
  private fun JsonObject.time() = EventTime(text("start"), text("end"), getValue("allDay").jsonPrimitive.boolean, text("timeZone"))
  private fun epoch(s: String) = LocalDateTime.parse(s.removeSuffix("Z")).toInstant(ZoneOffset.UTC).toEpochMilli()

  @Test fun expand() {
    for (c in cases("expand")) {
      val limit = c["limit"]?.jsonPrimitive?.int ?: Int.MAX_VALUE
      val days = Recurrence.expand(Recurrence.parse(c.text("rrule"))!!, c.text("start"), Zones.dayOf(c.text("from")), Zones.dayOf(c.text("to")), limit)
      assertEquals(c.text("name"), c.texts("dates"), days.map(Zones::isoDay).toList())
    }
  }

  @Test fun formatOneWay() {
    for (c in cases("format")) {
      assertEquals(c.text("out"), Recurrence.format(Recurrence.parse(c.text("in"))!!))
      assertEquals(c.text("out"), Recurrence.format(Recurrence.parse(c.text("out"))!!))
    }
  }

  @Test fun unsupported() {
    for (c in cases("unsupported")) {
      assertNull(c.text("rrule"), Recurrence.parse(c.text("rrule")))
      assertEquals(c.text("rrule"), c.text("why"), Recurrence.problem(c.text("rrule")))
    }
    assertNull(Recurrence.problem("FREQ=DAILY"))
  }

  @Test fun describe() {
    for (c in cases("describe")) assertEquals(c.text("rrule"), c.text("text"), Recurrence.describe(Recurrence.parse(c.text("rrule"))!!, c.textOrNull("start")))
  }

  @Test fun zones() {
    for (c in cases("zones")) {
      val name = c.text("local") + " " + c.text("zone")
      assertEquals(name, epoch(c.text("epoch")), Zones.toEpoch(c.text("local"), c.text("zone")))
      assertEquals(name, c.text("back"), Zones.toLocal(epoch(c.text("epoch")), c.text("zone")))
    }
    assertTrue(Zones.isTimeZone("Europe/Berlin") && Zones.isTimeZone("europe/berlin") && Zones.isTimeZone("EST"))
    assertFalse(Zones.isTimeZone("") || Zones.isTimeZone("Mars/Olympus") || Zones.isTimeZone("+03:30"))
  }

  @Test fun occurrences() {
    for (c in cases("occurrences")) {
      val event = c.getValue("event").jsonObject
      val replacing = c.getValue("replacing").jsonArray.mapIndexed { i, r -> Occurrences.Replacing(r.jsonObject.text("originalStart"), r.jsonObject.time(), i) }
      val got = Occurrences.of(
        event.time(), event.textOrNull("rrule"), event.texts("exdates"), replacing,
        epoch(c.text("from")), c.textOrNull("to")?.let(::epoch) ?: Long.MAX_VALUE, c.text("allDayZone"), c["limit"]?.jsonPrimitive?.int ?: 5000,
      )
      val expected = c.getValue("expect").jsonArray.map { it.jsonObject }.map {
        EventOccurrence(it.text("start"), epoch(it.text("startAt")), epoch(it.text("endAt")), it["replacing"]?.jsonPrimitive?.int)
      }
      assertEquals(c.text("name"), expected, got)
    }
  }

  @Test fun presets() {
    for (c in cases("presets")) {
      val expected = c.getValue("presets").jsonArray.map { it.jsonObject }.map { RulePreset(it.text("id"), it.text("rrule"), it.text("text")) }
      assertEquals(c.text("start"), expected, Recurrence.presets(c.text("start")))
    }
  }

  @Test fun split() {
    for (c in cases("split")) {
      val event = c.getValue("event").jsonObject
      val expected = c.textOrNull("before")?.let { SplitRule(it, c.text("after")) }
      assertEquals(c.text("name"), expected, Occurrences.split(event.time(), event.textOrNull("rrule"), c.text("at")))
    }
  }

  @Test fun anyWindowGivesTheSameDays() {
    for (c in cases("expand")) {
      val rule = Recurrence.parse(c.text("rrule"))!!
      val first = Zones.dayOf(c.text("start"))
      val all = Recurrence.expand(rule, c.text("start"), first, first + 5000).toList()
      for (window in listOf(first + 1 until first + 40, first + 777 until first + 1600, first + 4000 until first + 5000)) {
        assertEquals(c.text("name"), all.filter { it in window }, Recurrence.expand(rule, c.text("start"), window.first, window.last + 1).toList())
      }
    }
  }

  @Test fun endsByItself() {
    for (r in listOf("FREQ=DAILY;BYMONTH=2;BYMONTHDAY=30", "FREQ=MONTHLY;BYMONTH=2;BYMONTHDAY=30", "FREQ=YEARLY;BYMONTH=1;BYDAY=6MO", "FREQ=WEEKLY;BYSETPOS=9")) {
      assertEquals(r, 1, Recurrence.expand(Recurrence.parse(r)!!, "2026-01-01").count())
    }
    assertEquals(80, Recurrence.expand(Rule(Freq.YEARLY, interval = 100), "2026-01-01").count()) // up to the year 9999
    assertEquals(0, Recurrence.expand(Rule(Freq.DAILY), "2026-01-01", from = Long.MAX_VALUE).count())
    assertEquals(Zones.dayOf("2026-01-01"), Recurrence.expand(Rule(Freq.DAILY), "2026-01-01").first())
  }
}
