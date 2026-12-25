package app.coco.jobs.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.ui.graphics.vector.ImageVector
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.Basics
import app.coco.jobs.data.Bullet
import app.coco.jobs.data.Document
import app.coco.jobs.data.EDUCATION
import app.coco.jobs.data.Entry
import app.coco.jobs.data.EntryCounts
import app.coco.jobs.data.EntryData
import app.coco.jobs.data.JOB
import app.coco.jobs.data.Material
import app.coco.jobs.data.PROJECT
import app.coco.jobs.data.VOLUNTEER
import app.coco.jobs.data.WRITING
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A type of entry: what one is called and the title of its list. */
data class EntryType(val id: String, val one: String, val many: String)

/** In the order they are shown. */
val ENTRY_TYPES = listOf(
  EntryType(JOB, "Job", "Jobs"),
  EntryType(PROJECT, "Project", "Projects"),
  EntryType(VOLUNTEER, "Volunteering", "Volunteering"),
  EntryType(EDUCATION, "Education", "Education"),
  EntryType(WRITING, "Writing", "Writing"),
)

fun entryIcon(type: String): ImageVector = when (type) {
  JOB -> Icons.Outlined.WorkOutline
  PROJECT -> Icons.Outlined.Code
  VOLUNTEER -> Icons.Outlined.VolunteerActivism
  EDUCATION -> Icons.Outlined.School
  else -> Icons.AutoMirrored.Outlined.Article
}

fun entryType(id: String): EntryType = ENTRY_TYPES.firstOrNull { it.id == id } ?: EntryType(id, id, id)

/** The one switch of an entry. */
const val ON_CV = "Can be on my CV"

val PROJECT_STATUSES = listOf("idea" to "Idea", "in_progress" to "In progress", "shipped" to "Shipped")
val CERTIFICATES = listOf("none" to "None", "expected" to "Expected", "received" to "Received")

fun levelName(level: String): String = if (level == "native") "Native" else level

/** What an entry is called in a list. */
fun entryTitle(type: String, d: EntryData): String = when (type) {
  JOB, VOLUNTEER -> d.title ?: d.organization
  EDUCATION -> listOfNotNull(d.degree, d.field).joinToString(", ").ifEmpty { d.school }
  else -> d.title
} ?: "Untitled"

fun entryTitle(e: Entry): String = entryTitle(e.type, e.data)

/** The facts of an entry below its title, each on a line of its own. */
fun entryFacts(e: Entry): List<String> {
  val d = e.data
  return when (e.type) {
    JOB, VOLUNTEER -> listOfNotNull(d.organization.takeIf { d.title != null }, d.about, period(d.start, d.end), d.location, d.weeklyHours?.let { "${number(it)} hours a week" })
    PROJECT -> listOfNotNull(d.status?.let { s -> PROJECT_STATUSES.firstOrNull { it.first == s }?.second ?: s }, d.note, d.tags?.joinToString(", "), d.users?.let { "Users: $it" })
    EDUCATION -> listOfNotNull(
      d.school.takeIf { d.degree != null || d.field != null },
      studied(d.start, d.end),
      d.location,
      d.coursework?.joinToString(", ", prefix = "Coursework: "),
      d.certificate?.let { c -> "Certificate: ${CERTIFICATES.firstOrNull { it.first == c }?.second?.lowercase() ?: c}" },
    )
    else -> listOfNotNull(d.date?.let(::bothDates))
  }
}

/** "Material: 3", "Bullets: 5"; what there is none of is left out. */
fun countsText(c: EntryCounts): List<String> =
  listOf("Material" to c.material, "Bullets" to c.bullets, "Documents" to c.documents).filter { it.second > 0 }.map { "${it.first}: ${it.second}" }

/** The newest first; what has no date yet on top. */
fun sorted(entries: List<Entry>): List<Entry> = entries.sortedWith(
  compareByDescending<Entry> { e ->
    val d = e.data
    when (e.type) {
      JOB, VOLUNTEER -> if (d.end == null) "9999" else d.end
      EDUCATION -> d.end ?: "9999"
      WRITING -> d.date ?: "9999"
      else -> "" // projects have no dates
    }
  }.thenByDescending { it.data.start ?: "" }.thenByDescending { it.createdAt },
)

/** "2024-03" as "March 2024", "2024" as it is: Gregorian only, as it goes on a CV. */
fun monthText(month: String): String {
  val y = month.substringBefore('-').toIntOrNull()
  val m = month.substringAfter('-', "").toIntOrNull()
  return if (y == null || m == null || m !in 1..12) month else "${Cal.monthName(Calendar.Gregorian, m)} $y"
}

/** "March 2024 – now"; null without a single month. */
fun period(start: String?, end: String?): String? = when {
  start != null -> "${monthText(start)} – ${end?.let(::monthText) ?: "now"}"
  end != null -> "Until ${monthText(end)}"
  else -> null
}

/** The same for what may be open without being now: "Since March 2024". */
fun studied(start: String?, end: String?): String? = when {
  start != null && end == null -> "Since ${monthText(start)}"
  start != null && start == end -> monthText(start)
  else -> period(start, end)
}

/** 20 instead of 20.0. */
fun number(n: Double): String = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()

/** A day in both calendars: "14 July 2026 · 23 Tir 1405". */
fun bothDates(iso: String): String {
  val day = CalDate.parseIso(iso) ?: return iso
  return "${Cal.format(Calendar.Gregorian, day)} · ${Cal.format(Calendar.Jalali, Cal.convert(day, Calendar.Gregorian, Calendar.Jalali))}"
}

/** A moment: its day as [bothDates] writes it, then the time on the phone's clock ("14 July 2026 · 23 Tir 1405, 09:07"). */
fun momentText(millis: Long, use24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
  val moment = Instant.ofEpochMilli(millis).atZone(zone)
  return "${bothDates(moment.toLocalDate().toString())}, ${DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a", locale).format(moment)}"
}

fun materialAuthor(m: Material): String = if (m.addedBy == BY_OWNER) "Written by you" else "Added by ${m.addedBy}"

/** Where an agent found it, a line per fact. */
fun sourceLines(m: Material): List<String> =
  listOfNotNull(m.source?.repository?.let { "Repository: $it" }, m.source?.commit?.let { "Commit: $it" }, m.source?.link?.let { "Link: $it" })

fun bulletAuthor(b: Bullet): String = if (b.author == BY_OWNER) "Written by you" else "Drafted by AI, not in your words yet"

fun bulletLines(b: Bullet): List<String> = listOfNotNull(
  bulletAuthor(b),
  b.skills.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Skills: "),
  b.angle.takeIf { it.isNotBlank() }?.let { "Angle: $it" },
)

fun sizeText(bytes: Long): String = when {
  bytes >= 1_000_000 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
  bytes >= 1_000 -> "${bytes / 1_000} KB"
  else -> "$bytes bytes"
}

fun documentLines(d: Document, use24Hour: Boolean): List<String> = listOf(sizeText(d.size), "Added ${momentText(d.createdAt, use24Hour)}")

/** What Basics holds, a line per fact; empty when nothing was filled in. */
fun basicsLines(b: Basics): List<String> = listOfNotNull(
  b.email.ifBlank { null },
  b.phone.ifBlank { null },
  b.location.ifBlank { null },
  *b.links.map { if (it.label.isBlank()) it.url else "${it.label}: ${it.url}" }.toTypedArray(),
  b.visa.ifBlank { null }?.let { "Visa: $it" },
  b.earliestStart.ifBlank { null }?.let { "Earliest start: $it" },
)

/** The beginning of a long text for a list; the whole of it is one tap away. */
fun preview(text: String, max: Int = 280): String {
  if (text.length <= max) return text
  // Up to the last whole word, unless that would leave little of it.
  val end = text.take(max + 1).indexOfLast { it.isWhitespace() }.takeIf { it > max / 2 } ?: max
  return text.take(end).trimEnd() + " …"
}

/** "0:07", "12:30". */
fun clockText(seconds: Int): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

/** What was typed as a web address: "example.org" means https. Null when it can't be one. */
fun webAddress(typed: String): String? {
  val t = typed.trim()
  val url = if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(t)) t else "https://$t"
  return url.takeIf { Regex("^https?://[^\\s/]+\\.[^\\s]+$", RegexOption.IGNORE_CASE).matches(it) }
}
