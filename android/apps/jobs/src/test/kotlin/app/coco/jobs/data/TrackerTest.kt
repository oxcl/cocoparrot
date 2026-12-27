package app.coco.jobs.data

import app.coco.core.network.ApiException
import app.coco.core.store.JdbcSqlDb
import app.coco.jobs.ui.changedFacts
import app.coco.jobs.ui.factsOf
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val ZONE = ZoneId.of("Asia/Yerevan")
private fun at(day: String, hour: Int = 9) = LocalDate.parse(day).atTime(hour, 0).atZone(ZONE).toInstant().toEpochMilli()

/** The jobs on the phone alone, on a real SQLite. */
class TrackerTest {
  private val db = JdbcSqlDb().also { db -> TrackerDb.SCHEMA.forEach { db.exec(it) } }
  private var now = at("2026-12-26", 14)
  private var changes = 0
  private fun open() = Tracker({ db }, { now }, { ZONE }) { changes++ }
  private val tracker = open()

  private suspend fun add(title: String = "Gardener", url: String? = null, deadline: String? = null) = newId().also { tracker.add(Job(it, title, "Parks", url = url, deadline = deadline)) }
  private fun refused(block: suspend () -> Unit) = assertThrows(ApiException::class.java) { runBlocking { block() } }
  private suspend fun todo() = tracker.today().todo.map { it.type to it.title }
  private suspend fun shown(filter: String, query: String = "") = tracker.jobs(filter, query).jobs.map { it.title }

  @Test fun aJobIsKeptWithItsHistory() = runBlocking<Unit> {
    val id = add()
    val change = tracker.submitted(id, Sent(at("2026-12-20"), at("2026-12-27")))
    tracker.setJobStatus(StatusChange(listOf(id), INTERVIEW))
    val job = open().job(id)
    assertEquals(listOf("Interview", "Applied", "Saved"), job.activity.map { it.summary })
    assertEquals(INTERVIEW to at("2026-12-20"), job.status to job.submittedAt)
    assertNull("the interview came: no follow-up", job.followUpAt)
    assertEquals(1, change.activity.size)
    assertTrue(changes > 0)
  }

  @Test fun theListIsNarrowedByStatusAndWords() = runBlocking<Unit> {
    val a = add("Gardener"); add("Baker"); val c = add("Cook")
    tracker.setJobStatus(StatusChange(listOf(a), REJECTED))
    tracker.submitted(c)
    assertEquals(listOf("Baker"), shown(FILTER_ACTIVE))
    assertEquals(listOf("Cook"), shown(FILTER_SUBMITTED))
    assertEquals(listOf("Gardener"), shown(FILTER_CLOSED))
    assertEquals(emptyList<String>(), shown(FILTER_ACTIVE, "cook"))
    assertEquals(mapOf(FILTER_ACTIVE to 0, FILTER_SUBMITTED to 1, FILTER_CLOSED to 0), tracker.jobs(FILTER_ACTIVE, "COOK parks").counts)
  }

  @Test fun theSameAddressIsOneJob() = runBlocking<Unit> {
    val id = add(url = "https://Example.com/jobs/1/?utm_source=x")
    val again = tracker.add(Job("other", "Again", url = "https://example.com/jobs/1#")).value
    assertEquals(id to true, again.job.id to again.duplicate)
    assertEquals(false, tracker.add(Job("third", url = "https://example.com/jobs/1?id=2")).value.duplicate)
    // Neither has one: they are two.
    add(); add()
    assertEquals(4, tracker.everything().size)
  }

  @Test fun everyChangeCanBeTakenBackUntilThereIsAnother() = runBlocking<Unit> {
    val id = add()
    val note = tracker.addNote(id, NewNote("n1", "Ask about tools"))
    val changed = tracker.saveNote("n1", "Ask about boots")
    refused { tracker.undo(note.activity.single()) }
    tracker.undo(changed.activity.single())
    assertEquals("Ask about tools", tracker.job(id).notes.single().text)
    tracker.undo(note.activity.single())
    assertEquals(emptyList<Note>(), tracker.job(id).notes)

    val deleted = tracker.deleteJobs(listOf(id))
    refused { tracker.job(id) }
    tracker.undo(deleted.activity.single())
    assertEquals(listOf("Saved"), tracker.job(id).activity.map { it.summary })
    refused { tracker.undo(deleted.activity.single()) }
  }

  @Test fun startingAgainKeepsHistoryButNotUndoAndForgetsTheDeleted() = runBlocking<Unit> {
    val kept = add(); val gone = add()
    val status = tracker.setJobStatus(StatusChange(listOf(kept), OFFER))
    tracker.deleteJobs(listOf(gone))
    val later = open()
    assertEquals(listOf("Offer", "Saved"), later.job(kept).activity.map { it.summary })
    refused { later.undo(status.activity.single()) }
    assertEquals(0L, db.query("SELECT COUNT(*) FROM activity WHERE job_id = ?", gone) { it.long(0) }.single())
  }

  @Test fun factsAreChangedAndEmptied() = runBlocking<Unit> {
    val id = add(deadline = "2027-01-10")
    val job = tracker.job(id)
    val was = factsOf(job)
    tracker.saveJob(id, changedFacts(was, was.copy(title = "Head gardener", deadline = null, followUpOn = "2027-01-04"))!!)
    val now = tracker.job(id)
    assertEquals(listOf("Head gardener", "Parks", null), listOf(now.title, now.company, now.deadline))
    assertNotNull(now.followUpAt)
    assertEquals("nothing changed, nothing in the history", emptyList<Long>(), tracker.saveJob(id, JsonObject(emptyMap())).activity)
    refused { tracker.saveJob(id, changedFacts(was, was.copy(title = "x".repeat(301)))!!) }
  }

  @Test fun peopleAreKeptWithTheJob() = runBlocking<Unit> {
    val id = add()
    tracker.addPerson(id, Contact("c1", "Sam"))
    tracker.savePerson(id, Contact("c1", "Sam", role = "Boss"))
    assertEquals(listOf("Boss"), tracker.job(id).contacts.map { it.role })
    tracker.undo(tracker.deletePerson(id, "c1").activity.single())
    assertEquals(1, tracker.job(id).contacts.size)
  }

  @Test fun todayHasOnlyWhatIsDue() = runBlocking<Unit> {
    add("Far", deadline = "2026-12-30")
    assertEquals(emptyList<Any>(), todo())
    assertEquals(Counted(1, true), tracker.held.value)
    add("Soon", deadline = "2026-12-29"); add("Now", deadline = "2026-12-26"); add("Late", deadline = "2026-12-25"); add("Tomorrow", deadline = "2026-12-27")
    assertEquals(listOf("The deadline has passed", "Apply today", "Apply by tomorrow", "Apply in the next 3 days"), todo().map { it.second })
    now = at("2026-12-27", 0)
    assertEquals("a day later", 5, todo().size)
  }

  @Test fun aFollowUpIsDoneOrPutOff() = runBlocking<Unit> {
    val id = add()
    tracker.submitted(id, Sent(now, at("2027-01-02")))
    assertEquals(emptyList<Any>(), todo())
    now = at("2027-01-02", 7)
    val item = tracker.today().todo.single()
    assertEquals(FOLLOW_UP, item.type)
    tracker.act(item.id, "later")
    assertEquals(at("2027-01-09"), tracker.job(id).followUpAt)
    refused { tracker.act(item.id, "done") }
    now = at("2027-01-10")
    val done = tracker.act(item.id, "done")
    assertNull(tracker.job(id).followUpAt)
    tracker.undo(done.activity.single())
    assertEquals(1, todo().size)
  }

  @Test fun anOfferIsAnswered() = runBlocking<Unit> {
    val id = add()
    tracker.setJobStatus(StatusChange(listOf(id), OFFER))
    tracker.act(tracker.today().todo.single().id, "decline")
    assertEquals(CLOSED to "You declined the offer", tracker.job(id).let { it.status to it.statusReason })
    assertEquals(emptyList<Any>(), todo())
  }

  @Test fun jobsGoToAServerAndStayWhereItRefusesThem() = runBlocking<Unit> {
    val a = add("A"); add("B"); add("C")
    tracker.addNote(a, NewNote("n1", "Hello"))
    val sent = mutableListOf<Job>()
    assertTrue(tracker.handOver { if (it.title == "B") throw IOException("no route") else sent += it })
    assertEquals(listOf("A", "C"), sent.map { it.title })
    assertEquals(listOf("Wrote a note", "Saved"), sent[0].activity.map { it.summary })
    assertEquals(listOf("B"), tracker.everything().map { it.title })
    assertEquals(1, tracker.left.value!!.left)
    assertNotNull(tracker.left.value!!.problem)
    assertTrue(tracker.handOver { })
    assertNull(tracker.left.value)
    assertEquals(Counted(0, false), tracker.held.value)
    assertEquals(false, tracker.handOver { error("nothing is left") })
  }

  @Test fun calendarRingsForDeadlinesAndFollowUps() {
    val jobs = listOf(
      Job("a", "Gardener", "Parks", deadline = "2026-12-28", status = FOUND),
      Job("b", "Baker", status = SUBMITTED, followUpAt = at("2026-12-26")),
      Job("c", "Sent", status = SUBMITTED, deadline = "2026-12-28"),
      Job("d", "Over", status = REJECTED, followUpAt = at("2026-12-30")),
      Job("e", "Past", deadline = "2026-12-25", status = FOUND),
      Job("f", "Far", deadline = "2027-12-25", status = FOUND),
    )
    val all = remindersFor(jobs.mapNotNull { it.due() }, now, ZONE)
    assertEquals(listOf("tomorrow|a|2026-12-27", "today|a|2026-12-28", "followup|b|2026-12-26"), all.map { it.id })
    assertEquals("Gardener, Parks", all[0].text)
    assertEquals(LocalDateTime.parse("2026-12-27T09:00").atZone(ZONE).toInstant().toEpochMilli(), all[0].times.single().dueAt)
  }
}
