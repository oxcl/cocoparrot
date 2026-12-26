package app.coco.jobs.ui

import androidx.compose.runtime.Composable
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.Tone
import app.coco.core.ui.Tones
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.CLOSED
import app.coco.jobs.data.FILTER_ACTIVE
import app.coco.jobs.data.FILTER_CLOSED
import app.coco.jobs.data.FILTER_SKIPPED
import app.coco.jobs.data.FILTER_SUBMITTED
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.INTERVIEW
import app.coco.jobs.data.Job
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.OFFER
import app.coco.jobs.data.PREPARING
import app.coco.jobs.data.READY
import app.coco.jobs.data.REJECTED
import app.coco.jobs.data.Research
import app.coco.jobs.data.SHORTLISTED
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.UNKNOWN
import java.net.URI
import java.time.LocalDate

/** A status a job can have: its name, and what setting it means and starts. */
data class JobStatus(val id: String, val label: String, val meaning: String)

/** In the order a job goes through them. */
val JOB_STATUSES = listOf(
  JobStatus(FOUND, "Found", "An agent judges it. One that is judged already goes on to research."),
  JobStatus(SHORTLISTED, "Shortlisted", "It fits. An agent researches the company, then writes the CV."),
  JobStatus(PREPARING, "Preparing", "An agent writes the CV, without more research."),
  JobStatus(READY, "Ready to submit", "Everything is written. Its CV must have nothing open."),
  JobStatus(SUBMITTED, "Submitted", "You sent the application. The CV and the answers are kept as they are now."),
  JobStatus(INTERVIEW, "Interview", "They want to talk to you."),
  JobStatus(OFFER, "Offer", "They want you."),
  JobStatus(REJECTED, "Rejected", "They said no."),
  JobStatus(SKIPPED, "Skipped", "You don't want it. Nothing more is done for it."),
  JobStatus(CLOSED, "Closed", "It is over, or the job is gone. Nothing more is done for it."),
)

/** What a status is called here: fewer of them on a phone without a server. */
@Composable
fun statusLabel(id: String): String = if (phoneAlone() != null) trackerStatus(id).label else jobStatus(id).label

fun jobStatus(id: String): JobStatus = JOB_STATUSES.firstOrNull { it.id == id } ?: JobStatus(id, id, "")

val JOB_FILTERS = listOf(FILTER_ACTIVE to "Active", FILTER_SUBMITTED to "Submitted", FILTER_SKIPPED to "Skipped", FILTER_CLOSED to "Closed")

/** "Skip" is for jobs that weren't sent. */
fun canSkip(j: JobSummary): Boolean = j.status in setOf(FOUND, SHORTLISTED, PREPARING, READY)

/** "Bring back" is for jobs that ended. */
fun canBringBack(j: JobSummary): Boolean = j.status in setOf(SKIPPED, REJECTED, CLOSED)

fun Job.summary() = JobSummary(id, title, company, location, salary, status, statusReason, verdict, verdictLine, priority, postedOn, createdAt, needsDetails, url, deadline)

/** "example.org" of an address; null when it has none. */
fun hostOf(url: String?): String? = url?.let { runCatching { URI(it).host }.getOrNull() }?.removePrefix("www.")

/** What a job is called, whatever is known about it. */
fun jobTitle(j: JobSummary): String = j.title.ifBlank { j.company.takeIf { it.isNotBlank() }?.let { "A job at $it" } ?: hostOf(j.url)?.let { "A job on $it" } ?: "A job added as text" }

/** The word "unknown" as a sentence of its own; null when there is nothing to say. */
fun known(what: String, value: String): String? = when {
  value.isBlank() -> null
  value == UNKNOWN -> "$what unknown"
  else -> value
}

/** The verdict as a word; null while there is none. */
fun verdictWord(verdict: String?): String? = when (verdict) {
  null -> null
  "apply" -> "Apply"
  "skip" -> "Skip"
  else -> verdict
}

/** A priority in words; null while there is none. */
fun priorityWord(priority: Int?): String? = priority?.let { listOf("Lowest", "Low", "Medium", "High", "Top").getOrNull(it - 1) }?.let { "$it priority" }

/** Why a job has its status, when that says more than the verdict does. */
fun statusReason(j: JobSummary): String? = j.statusReason.takeIf { it.isNotBlank() && it != j.verdictLine }

/** What a job in a list says below its title and company, each on a line of its own. */
data class JobLines(
  val location: String?,
  val salary: String?,
  val status: String,
  val reason: String?,
  val verdict: String?,
  val verdictLine: String?,
  /** What holds the job up, or that it waits for a verdict. */
  val notes: List<String>,
)

fun jobLines(j: JobSummary): JobLines = JobLines(
  location = known("Location", j.location),
  salary = known("Salary", j.salary),
  status = jobStatus(j.status).label,
  reason = statusReason(j),
  verdict = verdictWord(j.verdict),
  verdictLine = j.verdictLine.takeIf { j.verdict != null && it.isNotBlank() },
  notes = listOfNotNull(
    "Not judged yet".takeIf { j.verdict == null && j.status == FOUND },
    "An agent finds out the missing details".takeIf { j.needsDetails && j.status == FOUND },
  ),
)

/** The hue of a status: green for what goes well, red for a no, yellow while something is being made or prepared for. */
fun statusTone(status: String): Tone = when (status) {
  SHORTLISTED, SUBMITTED -> Tones.Blue
  PREPARING, INTERVIEW -> Tones.Amber
  READY, OFFER -> Tones.Green
  REJECTED -> Tones.Red
  else -> Tones.Neutral
}

fun verdictTone(verdict: String?): Tone = when (verdict) {
  "apply" -> Tones.Green
  "skip" -> Tones.Red
  else -> Tones.Neutral
}

/** A posting date for the first line of a card, a calendar per line; with the year when it isn't this one. */
fun postedText(iso: String, today: LocalDate = LocalDate.now()): String {
  val day = CalDate.parseIso(iso) ?: return iso
  val shamsi = Cal.convert(day, Calendar.Gregorian, Calendar.Jalali)
  val year = day.y != today.year
  return "${Cal.format(Calendar.Gregorian, day, year = year)}\n${Cal.format(Calendar.Jalali, shamsi, year = year)}"
}

/** Everything known about a job besides its title and company, with what it is called. */
fun jobFacts(j: Job): List<Pair<String, String>> = listOfNotNull(
  ("Location" to j.location).takeIf { j.location.isNotBlank() },
  ("Salary" to j.salary).takeIf { j.salary.isNotBlank() },
  ("Language" to j.language).takeIf { j.language.isNotBlank() },
  ("Visa" to j.visa).takeIf { j.visa.isNotBlank() },
  j.postedOn?.let { "Posted" to bothDates(it) },
  j.deadline?.let { "Apply until" to bothDates(it) },
).map { (name, text) -> name to if (text == UNKNOWN) "Unknown" else text }

/** What was found out about the company, with what each part is called. What nobody could find out is said too. */
fun researchParts(r: Research): List<Pair<String, String>> = listOf(
  "What they make" to r.product,
  "Technology" to r.stack,
  "News" to r.news,
  "Money" to r.funding,
  "Blog" to r.blog,
  "GitHub" to r.github,
).filter { it.second.isNotBlank() }.map { (name, text) -> name to if (text == UNKNOWN) "Unknown" else text }

/** What the file of a CV is called when it leaves the app: the reader sees it, so it says nothing about other jobs. */
fun cvName(owner: String, whatFor: String = ""): String =
  listOf("CV ${owner.trim()}".trim(), whatFor.trim()).filter { it.isNotEmpty() }.joinToString(", ") + ".pdf"

/** Who did something, as history names them. */
fun byWhom(actor: String): String = when (actor) {
  BY_OWNER -> "By you"
  "system" -> "By Coco Jobs itself"
  else -> "By $actor"
}
