package app.coco.calendar.ics

import app.coco.calendar.core.Event
import app.coco.core.network.CocoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The contract shared with packages/calendar: fixtures/ics.json. */
class IcsFixturesTest {
  @Serializable private data class Options(val timeZone: String = "UTC", val maxEvents: Int = 2000, val method: String = "PUBLISH", val name: String? = null, val now: Long = 0)
  @Serializable private data class Parse(val name: String, val text: String, val options: Options = Options(), val method: String, val events: List<Event>, val notes: List<String>)
  @Serializable private data class Write(val name: String, val events: List<Event>, val options: Options, val text: String)
  @Serializable private data class Fixtures(val parse: List<Parse>, val write: List<Write>)

  private val fixtures = Json(CocoJson) { ignoreUnknownKeys = false }.decodeFromString<Fixtures>(File(System.getProperty("coco.fixtures"), "ics.json").readText())

  @Test fun reads() {
    assertTrue(fixtures.parse.size > 40)
    for (c in fixtures.parse) assertEquals("${c.name}\n${c.text}", ParsedIcs(c.method, c.events, c.notes), IcsParse.parse(c.text, c.options.timeZone, c.options.maxEvents))
  }

  @Test fun writes() {
    for (c in fixtures.write) assertEquals(c.name, c.text, IcsWrite.write(c.events, c.options.now, c.options.method, c.options.name))
  }

  private fun event(vararg lines: String) = (listOf("BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:u1", "SUMMARY:Test") + lines + listOf("END:VEVENT", "END:VCALENDAR")).joinToString("\r\n")

  @Test fun everyWindowsZoneIsOneWeKnow() {
    assertTrue(WINDOWS_ZONES.size > 130)
    for (zone in WINDOWS_ZONES.values) assertEquals(zone, IcsZones.find(zone))
  }

  @Test fun onlyNamesOthersKnowAreTimeZones() {
    // Java reads all of these, the server none.
    for (name in listOf("GMT+0100", "UTC+1", "+01:00", "Z", "IST")) assertEquals(null, IcsZones.find(name))
  }

  @Test fun aHugeTextIsCutAndNothingTakesLong() {
    fun mb(s: String) = s.repeat((MAX_ICS_BYTES - 5000) / s.length)
    fun observance(i: Int) = "BEGIN:DAYLIGHT\nDTSTART:16010101T0${i % 9}0000\nTZOFFSETFROM:+0100\nTZOFFSETTO:+0${i % 7}15\nRRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30;COUNT=999999\nEND:DAYLIGHT\n"
    val zones = (0..49).joinToString("") { z -> "BEGIN:VTIMEZONE\nTZID:z$z\n${(0..99).joinToString("", transform = ::observance)}END:VTIMEZONE\n" }
    val hostile = mapOf(
      "too big" to "é".repeat(MAX_ICS_BYTES / 2 + 1),
      "line breaks" to mb("\r"),
      "folds" to "BEGIN:VCALENDAR\nX:${mb("\n x")}",
      "backslashes" to event("DESCRIPTION:${mb("\\")}"),
      "spaces" to event("SUMMARY:x${mb(" ")}y", "DTSTART:20270111"),
      "quotes" to event("ATTENDEE;CN=${mb("\"")}"),
      "parameters" to event("DTSTART${mb(";a=b")}:20270111"),
      "dots" to "BEGIN:VCALENDAR\n${mb(".")}:x",
      "nesting" to "BEGIN:VCALENDAR\nBEGIN:VEVENT\n${mb("BEGIN:VALARM\n")}${"END:STANDARD\n".repeat(300)}",
      "digits" to event("DTSTART:${mb("2")}", "DURATION:P${"1".repeat(1000)}"),
      "@" to event("DTSTART:20270111", "ORGANIZER:mailto:${mb("@")}"),
      "%" to event("DTSTART:20270111", "ORGANIZER:mailto:${mb("%")}"),
      "excluded dates" to event("DTSTART:20270111T100000Z", "RRULE:FREQ=DAILY", "EXDATE:${mb("20270111T100000Z,")}"),
      "a long zone, often" to event("DTSTART:20270111T100000Z", "RRULE:FREQ=DAILY", "EXDATE;TZID=${"Z\u0001".repeat(200_000)}:${List(2000) { "20270112T100000" }.joinToString(",")}"),
      "zones" to "BEGIN:VCALENDAR\n$zones" + (0..1899).joinToString("") { "BEGIN:VEVENT\nUID:$it\nDTSTART;TZID=z${it % 50}:${1600 + it % 1300}0101T000000\nEND:VEVENT\n" } + "END:VCALENDAR",
    )
    for ((name, text) in hostile) {
      val begin = System.nanoTime()
      assertTrue(name, IcsParse.parse(text).notes.size <= 50)
      assertTrue(name, System.nanoTime() - begin < 5_000_000_000)
    }
  }
}
