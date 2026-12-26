package app.coco.calendar.ics

import app.coco.calendar.core.Event
import app.coco.core.calendar.Zones
import java.time.Instant
import java.time.ZoneId

// iCalendar files (RFC 5545, .ics) <-> events, on the phone itself. Twin of packages/calendar ics.ts, icsParse.ts and
// icsWrite.ts; packages/calendar/fixtures/ics.json is the contract both run.

/** What an .ics file holds. [events] have no id and no calendar; [notes] say what could not be read. */
data class ParsedIcs(val method: String, val events: List<Event>, val notes: List<String>)

internal const val MAX_ICS_BYTES = 1024 * 1024

/** Time zones as the server and other programs name them. */
internal object IcsZones {
  private val names: Map<String, String> by lazy { (ZoneId.getAvailableZoneIds() + listOf("EST", "MST", "HST")).associateBy { it.lowercase() } }

  /** The IANA zone of that name in its usual spelling; null for anything else (Java also takes "GMT+0100"). */
  fun find(name: String): String? = names[name.lowercase()]?.takeIf(Zones::isTimeZone)

  /** How far a zone is ahead of UTC at a moment, in ms. */
  fun offsetAt(at: Long, zone: String): Long = Zones.of(zone).rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds * 1000L
}
