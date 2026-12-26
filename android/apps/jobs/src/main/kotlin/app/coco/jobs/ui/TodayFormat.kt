package app.coco.jobs.ui

import app.coco.core.ui.Tone
import app.coco.core.ui.Tones
import app.coco.jobs.data.ANSWER_OFFER
import app.coco.jobs.data.DEADLINE
import app.coco.jobs.data.FOLLOW_UP
import app.coco.jobs.data.JobRef
import app.coco.jobs.data.JobSummary
import app.coco.jobs.data.TodayItem
import java.time.Instant
import java.time.ZoneId

const val REWRITE = "rewrite"
const val ANSWER = "answer"
const val SUBMIT = "submit"
const val MESSAGE = "message"
const val PREPARE = "prepare"
const val FAILED = "failed"

/** How many to-dos come at a time. */
private const val BATCH = 5

/** What kind of thing an item is, in a word, and the hue of its label. */
fun itemType(type: String): String = when (type) {
  REWRITE -> "Rewrite"
  ANSWER -> "Answer"
  SUBMIT -> "Submit"
  MESSAGE -> "Message"
  FOLLOW_UP -> "Follow up"
  DEADLINE -> "Deadline"
  ANSWER_OFFER -> "Offer"
  PREPARE -> "Prepare"
  "reply" -> "Reply"
  "rejected" -> "Rejected"
  "confirmed" -> "Confirmed"
  "interview" -> "Interview"
  "quiet" -> "Quiet agent"
  FAILED -> "Failed"
  else -> type
}

fun itemTone(type: String): Tone = when (type) {
  REWRITE, ANSWER, DEADLINE, "interview" -> Tones.Amber
  SUBMIT, ANSWER_OFFER, "confirmed" -> Tones.Green
  MESSAGE, FOLLOW_UP -> Tones.Blue
  PREPARE, "reply" -> Tones.Blue
  "rejected", FAILED -> Tones.Red
  else -> Tones.Neutral
}

/** The job an item is about: its title and its company, each on a line of its own. */
fun jobAndCompany(job: JobRef): String = listOf(jobTitle(JobSummary(job.id, job.title, job.company, url = job.url)), job.company).filter { it.isNotBlank() }.joinToString("\n")

/** What is on the closed card of an item below its job: all that an update says, or why something is needed. */
fun itemText(item: TodayItem): String? = item.data.text?.ifBlank { null } ?: item.why.ifBlank { null }

/** Which day something happened, a calendar per line, for the first line of a card. */
fun dayText(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
  postedText(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString())

/** The button that brings the next to-dos when [remaining] are left: "5 more", "2 more". */
fun moreLabel(remaining: Int): String = "${minOf(remaining, BATCH)} more"
