package app.coco.jobs.ui

import app.coco.jobs.data.CLOSED
import app.coco.jobs.data.FILTER_ACTIVE
import app.coco.jobs.data.FILTER_CLOSED
import app.coco.jobs.data.FILTER_SKIPPED
import app.coco.jobs.data.FILTER_SUBMITTED
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.INTERVIEW
import app.coco.jobs.data.OFFER
import app.coco.jobs.data.PREPARING
import app.coco.jobs.data.READY
import app.coco.jobs.data.REJECTED
import app.coco.jobs.data.SHORTLISTED
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.SUBMITTED
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How far a job is when nobody but the person works on it: the same statuses, fewer of them and in plain words. */
val TRACKER_STATUSES = listOf(
  JobStatus(FOUND, "Saved", "You may apply for it."),
  JobStatus(SUBMITTED, "Applied", "You sent your application."),
  JobStatus(INTERVIEW, "Interview", "They want to talk to you."),
  JobStatus(OFFER, "Offer", "They want you."),
  JobStatus(REJECTED, "Rejected", "They said no."),
  JobStatus(CLOSED, "Closed", "It is over, or you don't want it any more."),
)

fun trackerStatus(id: String): JobStatus = TRACKER_STATUSES.first {
  it.id == when (id) {
    SHORTLISTED, PREPARING, READY -> FOUND
    SKIPPED -> CLOSED
    else -> id
  }
}

/** The lists of jobs with how many are in each. What was skipped while there was an assistant can still be found. */
fun trackerFilters(counts: Map<String, Int>): List<Pair<String, String>> =
  listOfNotNull(FILTER_ACTIVE to "Saved", FILTER_SUBMITTED to "Applied", (FILTER_SKIPPED to "Skipped").takeIf { (counts[FILTER_SKIPPED] ?: 0) > 0 }, FILTER_CLOSED to "Closed")

/** A day (`YYYY-MM-DD`) as a moment in the middle of it, or at [hour]. */
fun dayMillis(iso: String, hour: Int = 12, zone: ZoneId = ZoneId.systemDefault()): Long = LocalDate.parse(iso).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

fun dayIso(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString()
