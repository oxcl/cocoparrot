package app.coco.jobs.data

import android.content.Context
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb
import app.coco.jobs.ui.summary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** What is due by the job itself, on this phone as on the server. */
const val DEADLINE = "deadline"
const val ANSWER_OFFER = "offer"
const val FOLLOW_UP = "followup"

/** So many days before a deadline it is in Today. */
const val DEADLINE_AHEAD = 3L

/** The hour of a day something is due at. */
const val DUE_HOUR = 9

/** How many days after applying a follow-up is offered, and how long it is put off. */
const val FOLLOW_UP_DAYS = 7L

/** What a deadline on [day] asks for, seen from [today]. */
fun deadlineTitle(day: LocalDate, today: LocalDate): String {
  val left = ChronoUnit.DAYS.between(today, day)
  return when {
    left < 0 -> "The deadline has passed"
    left == 0L -> "Apply today"
    left == 1L -> "Apply by tomorrow"
    else -> "Apply in the next $left days"
  }
}

/** The jobs database. Without a server it is the only copy there is: a new [VERSION] comes with its statements in `upgrades`. */
object TrackerDb {
  const val VERSION = 1

  val SCHEMA = listOf(
    // `json` is a Job, without what is worked out when it is read (items, activity).
    "CREATE TABLE jobs (id TEXT PRIMARY KEY, json TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
    // What happened to a job. `before`: the job as it was, '' when there was none; NULL: it can't be undone any more.
    "CREATE TABLE activity (id INTEGER PRIMARY KEY AUTOINCREMENT, job_id TEXT NOT NULL, at INTEGER NOT NULL, summary TEXT NOT NULL, before TEXT)",
    "CREATE INDEX activity_job ON activity (job_id, id)",
  )

  fun open(context: Context): SqlDb = AndroidSqlDb(context, "tracker.db", VERSION, SCHEMA, upgrades = emptyMap())
}

/** Jobs that are still only on this phone though there is a server: [left] of them, and why ([problem]; null while they are on their way). */
data class Moving(val left: Int, val problem: String?)

/** [reminds]: some of the [jobs] have a day to be reminded of. */
data class Counted(val jobs: Int, val reminds: Boolean)

/**
 * The jobs somebody keeps on this phone alone: no account, no server, no assistant. Everything is written here at once.
 * [onChange]: something was changed. Undoing lasts until the app is started again; the history stays.
 */
class Tracker(
  db: () -> SqlDb,
  private val now: () -> Long = System::currentTimeMillis,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
  private val onChange: () -> Unit = {},
) : JobsSource {
  private val db by lazy {
    db().also {
      it.exec("DELETE FROM activity WHERE job_id NOT IN (SELECT id FROM jobs)")
      it.exec("UPDATE activity SET before = NULL WHERE before IS NOT NULL")
    }
  }

  private val _held = MutableStateFlow<Counted?>(null)

  /** What there is; null until it was counted ([count]). */
  val held: StateFlow<Counted?> = _held.asStateFlow()

  suspend fun count() = io { _held.value = all().let { jobs -> Counted(jobs.size, jobs.any { it.due() != null }) } }

  // ---------------------------------------------------------------- Jobs

  override suspend fun jobs(filter: String, query: String, cursor: String?): JobsPage = io {
    val found = all().filter { matches(query, it.title, it.company, it.location, it.url) }
    JobsPage(
      found.filter { filterOf(it.status) == filter }.map { it.summary() },
      counts = TRACKER_FILTERS.associateWith { f -> found.count { filterOf(it.status) == f } },
    )
  }

  /** Everything here, newest first. */
  suspend fun everything(): List<Job> = io { all() }

  override suspend fun addJob(job: NewJob): Changed<SavedJob> =
    add(Job(job.id, job.title.orEmpty(), job.company.orEmpty(), job.location.orEmpty(), job.salary.orEmpty(), url = job.url, deadline = job.deadline, posting = job.posting.orEmpty()))

  /** Adds [job] as it is, saved for now. One with the same address is there already: that one is answered. */
  suspend fun add(job: Job): Changed<SavedJob> = change {
    all().firstOrNull { it.id == job.id || job.url != null && it.url?.let(::sameAddress) == sameAddress(job.url) }?.let { return@change Changed(SavedJob(whole(it), duplicate = it.id != job.id), emptyList()) }
    val new = job.copy(status = FOUND, createdAt = now())
    val row = write(null, new, "Saved")
    Changed(SavedJob(whole(new)), listOf(row))
  }

  override suspend fun job(id: String): Job = io { whole(get(id)) }

  override suspend fun saveJob(id: String, changes: JsonObject): Changed<Job> = change {
    val was = get(id)
    val job = CocoJson.decodeFromJsonElement(Job.serializer(), JsonObject(CocoJson.encodeToJsonElement(Job.serializer(), was).jsonObject + changes))
    if (job == was) Changed(whole(was), emptyList()) else write(was, job, "Changed the facts").let { Changed(whole(job), listOf(it)) }
  }

  override suspend fun setJobStatus(change: StatusChange): Changed<StatusChanged> = change {
    val rows = change.ids.map(::get).filter { it.status != change.status }.map { moveTo(it, change.status, change.reason.orEmpty()) }
    Changed(StatusChanged(rows.size), rows)
  }

  override suspend fun submitted(jobId: String, sent: Sent?): Changed<Unit> = change {
    val was = get(jobId)
    done(write(was, was.copy(status = SUBMITTED, statusReason = "", submittedAt = sent?.submittedAt ?: now(), followUpAt = sent?.followUpAt), "Applied"))
  }

  private fun moveTo(was: Job, status: String, reason: String): Long = write(
    was,
    was.copy(
      status = status, statusReason = reason,
      // Saved again: it wasn't sent.
      submittedAt = when (status) { FOUND -> null; SUBMITTED -> was.submittedAt ?: now(); else -> was.submittedAt },
      followUpAt = was.followUpAt.takeIf { status == SUBMITTED },
    ),
    when (status) { FOUND -> "Back to saved"; SUBMITTED -> "Applied"; INTERVIEW -> "Interview"; OFFER -> "Offer"; REJECTED -> "Rejected"; else -> "Closed" },
  )

  override suspend fun deleteJobs(ids: Collection<String>): Changed<Unit> = change { Changed(Unit, ids.map { write(get(it), null, "Deleted") }) }

  // ---------------------------------------------------------------- Notes and people

  override suspend fun addNote(jobId: String, note: NewNote): Changed<Note> = change {
    val was = get(jobId)
    val new = Note(note.id, note.text, createdAt = now(), updatedAt = now())
    Changed(new, listOf(write(was, was.copy(notes = was.notes + new), "Wrote a note")))
  }

  override suspend fun saveNote(id: String, text: String): Changed<Note> = change {
    val was = withNote(id)
    val new = was.notes.first { it.id == id }.copy(text = text, updatedAt = now())
    Changed(new, listOf(write(was, was.copy(notes = was.notes.map { if (it.id == id) new else it }), "Changed a note")))
  }

  override suspend fun deleteNote(id: String): Changed<Unit> = change {
    val was = withNote(id)
    done(write(was, was.copy(notes = was.notes.filter { it.id != id }), "Deleted a note"))
  }

  private fun withNote(id: String): Job = all().firstOrNull { job -> job.notes.any { it.id == id } } ?: throw gone("note")

  override suspend fun addPerson(jobId: String, person: Contact): Changed<Unit> = savePerson(jobId, person)

  /** Adds [person] to a job, or changes the one with its id. */
  override suspend fun savePerson(jobId: String, person: Contact): Changed<Unit> = change {
    val was = get(jobId)
    val known = was.contacts.any { it.id == person.id }
    done(write(was, was.copy(contacts = if (known) was.contacts.map { if (it.id == person.id) person else it } else was.contacts + person), if (known) "Changed ${person.name}" else "Added ${person.name}"))
  }

  override suspend fun deletePerson(jobId: String, id: String): Changed<Unit> = change {
    val was = get(jobId)
    val person = was.contacts.firstOrNull { it.id == id } ?: throw gone("person")
    done(write(was, was.copy(contacts = was.contacts - person), "Removed ${person.name}"))
  }

  // ---------------------------------------------------------------- Today

  /** What is due, the longest due first. */
  override suspend fun today(): Today = io { Today(todo = all().flatMap(::due).sortedBy { it.first }.map { it.second }) }

  override suspend fun moreToday(): Today = today()

  /** An offer is answered with `accept` or `decline`; a follow-up is `done`, not needed (`dismiss`) or for `later`; a deadline ends with `dismiss`. */
  override suspend fun act(itemId: String, action: String): Changed<Unit> = change {
    val (type, id) = itemId.split(':', limit = 2)
    val was = get(id)
    if (due(was).none { it.second.id == itemId }) throw ApiException(409, null, "It isn't due any more")
    done(
      when (type to action) {
        DEADLINE to "dismiss" -> moveTo(was, CLOSED, "You didn't apply")
        ANSWER_OFFER to "accept" -> moveTo(was, CLOSED, "You accepted the offer")
        ANSWER_OFFER to "decline" -> moveTo(was, CLOSED, "You declined the offer")
        FOLLOW_UP to "done" -> write(was, was.copy(followUpAt = null), "Followed up")
        FOLLOW_UP to "dismiss" -> write(was, was.copy(followUpAt = null), "No follow-up needed")
        FOLLOW_UP to "later" -> write(was, was.copy(followUpAt = dueAt(thisDay().plusDays(FOLLOW_UP_DAYS))), "Put the follow-up off")
        else -> error("$action isn't for $type")
      },
    )
  }

  /** The items of one job, each with the day it is due. */
  private fun due(job: Job): List<Pair<LocalDate, TodayItem>> {
    val ref = JobRef(job.id, job.title, job.company, job.url)
    val today = thisDay()
    val deadline = job.deadline?.takeIf { job.status == FOUND }?.let(::day)?.takeIf { it <= today.plusDays(DEADLINE_AHEAD) }?.let { day ->
      day to TodayItem("$DEADLINE:${job.id}", DEADLINE, job = ref, title = deadlineTitle(day, today), createdAt = job.createdAt, data = ItemData(url = job.url, deadline = job.deadline))
    }
    val follow = job.followUpAt?.takeIf { job.isOpen }?.let(::dayOf)?.takeIf { it <= today }?.let {
      it to TodayItem("$FOLLOW_UP:${job.id}", FOLLOW_UP, job = ref, title = "Follow up", why = "Ask how it stands, if you haven't heard from them.", createdAt = job.followUpAt, data = ItemData(submittedAt = job.submittedAt, contacts = job.contacts))
    }
    val offer = (today to TodayItem("$ANSWER_OFFER:${job.id}", ANSWER_OFFER, job = ref, title = "Answer the offer", createdAt = job.createdAt)).takeIf { job.status == OFFER }
    return listOfNotNull(deadline, follow, offer)
  }

  // ---------------------------------------------------------------- Undo

  /** Only while nothing else was changed on the job since. */
  override suspend fun undo(activityId: Long): Changed<Unit> = change {
    val row = db.query("SELECT job_id, before, id = (SELECT MAX(id) FROM activity WHERE job_id = a.job_id) FROM activity a WHERE id = $activityId") { Triple(it.string(0)!!, it.string(1), it.long(2) == 1L) }.firstOrNull()
    val before = row?.second ?: throw ApiException(409, null, "It can't be undone any more")
    if (!row.third) throw ApiException(409, null, "The job was changed since then")
    if (before.isEmpty()) db.exec("DELETE FROM jobs WHERE id = ?", row.first) else put(decode(before))
    db.exec("DELETE FROM activity WHERE id = ?", activityId)
    Changed(Unit, emptyList())
  }

  // ---------------------------------------------------------------- To a server

  private val moving = Mutex()
  private val _left = MutableStateFlow<Moving?>(null)

  /** What didn't get to the server yet; null when there is nothing. */
  val left: StateFlow<Moving?> = _left.asStateFlow()

  /**
   * Hands everything here to the server the person signed in to, one job at a time: it is taken off the phone when the
   * server has it. What the server doesn't take stays, and [left] says why. Answers whether anything moved.
   */
  suspend fun handOver(send: suspend (Job) -> Unit): Boolean = moving.withLock {
    val jobs = io { all().map(::whole) }.reversed()
    var problem: String? = null
    var stay = jobs.size
    for (job in jobs) {
      _left.value = Moving(stay, null)
      val failed = failure { send(job) }
      if (failed != null) {
        problem = failed
        continue
      }
      change { db.exec("DELETE FROM jobs WHERE id = ?", job.id); db.exec("DELETE FROM activity WHERE job_id = ?", job.id) }
      stay--
    }
    _left.value = if (stay == 0) null else Moving(stay, problem)
    stay < jobs.size
  }

  // ---------------------------------------------------------------- Internals

  private suspend fun <T> io(read: () -> T): T = withContext(Dispatchers.IO) { read() }

  private suspend fun <T> change(write: () -> T): T = io { db.transaction(write) }.also { count(); onChange() }

  /** Writes [job] in place of [was] (null: there is none) and what happened into its history; answers the row that undoes it. */
  private fun write(was: Job?, job: Job?, summary: String): Long {
    val id = (job ?: was)!!.id
    if (job != null) tooLong(job)?.let { throw ApiException(400, null, it) }
    if (job == null) db.exec("DELETE FROM jobs WHERE id = ?", id) else put(job)
    db.exec("INSERT INTO activity (job_id, at, summary, before) VALUES (?, ?, ?, ?)", id, now(), summary, was?.let(::encode).orEmpty())
    return db.query("SELECT MAX(id) FROM activity") { it.long(0) }.first()
  }

  private fun put(job: Job) {
    val json = encode(job)
    // Not REPLACE, which would move the row to the end of those from the same moment.
    db.exec("UPDATE jobs SET json = ?, updated_at = ? WHERE id = ?", json, now(), job.id)
    db.exec("INSERT OR IGNORE INTO jobs (id, json, created_at, updated_at) VALUES (?, ?, ?, ?)", job.id, json, job.createdAt, now())
  }

  private fun all(): List<Job> = db.query("SELECT json FROM jobs ORDER BY created_at DESC, rowid DESC") { decode(it.string(0)!!) }

  private fun get(id: String): Job = db.query("SELECT json FROM jobs WHERE id = ?", id) { decode(it.string(0)!!) }.firstOrNull() ?: throw gone("job")

  /** With its history, newest first, and what waits in Today. */
  private fun whole(job: Job): Job = job.copy(
    items = due(job).map { it.second },
    activity = db.query("SELECT id, at, summary FROM activity WHERE job_id = ? ORDER BY id DESC", job.id) { Activity(it.long(0), it.long(1), BY_OWNER, summary = it.string(2)!!, jobId = job.id) },
  )

  private fun done(row: Long) = Changed(Unit, listOf(row))
  private fun gone(what: String) = ApiException(404, null, "This $what isn't here any more")
  private fun encode(job: Job) = CocoJson.encodeToString(Job.serializer(), job.copy(items = emptyList(), activity = emptyList()))
  private fun decode(json: String) = CocoJson.decodeFromString(Job.serializer(), json)
  private fun thisDay(): LocalDate = dayOf(now())
  private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone()).toLocalDate()
  private fun dueAt(day: LocalDate): Long = day.atTime(DUE_HOUR, 0).atZone(zone()).toInstant().toEpochMilli()
}

private val TRACKER_FILTERS = listOf(FILTER_ACTIVE, FILTER_SUBMITTED, FILTER_CLOSED)

/** What to remind of; null when there is nothing. */
internal fun Job.due(): DueJob? = DueJob(id, title, company, url, deadline?.takeIf { status == FOUND }, followUpAt?.takeIf { isOpen }).takeIf { it.deadline != null || it.followUpAt != null }

/** What a server wouldn't take any more: said while it can be changed, not when everything is to move there. */
private fun tooLong(job: Job): String? {
  fun check(what: String, text: String, max: Int) = if (text.length > max) "$what is too long: ${text.length} characters, at most $max" else null
  return listOf(Triple("The title", job.title, 300), Triple("The company", job.company, 200), Triple("The place", job.location, 300), Triple("The pay", job.salary, 500), Triple("The web address", job.url.orEmpty(), 2000), Triple("The text of the ad", job.posting, 100_000))
    .plus(job.notes.map { Triple("The note", it.text, 10_000) })
    .plus(job.contacts.flatMap { listOf(Triple("The name", it.name, 200), Triple("What they do", it.role, 300), Triple("The address", it.link, 500), Triple("What is said about them", it.facts, 5000)) })
    .firstNotNullOfOrNull { (what, text, max) -> check(what, text, max) }
}

/** Still going on: saved, sent, talked about or offered. */
val Job.isOpen: Boolean get() = status !in setOf(REJECTED, CLOSED, SKIPPED)

private fun day(iso: String): LocalDate? = runCatching { LocalDate.parse(iso) }.getOrNull()

/** What makes two addresses the same job, as the server sees it: tracking and a slash at the end don't count. */
internal fun sameAddress(url: String): String {
  val (page, query) = url.substringBefore('#').let { it.substringBefore('?') to it.substringAfter('?', "") }
  val scheme = page.substringBefore("://")
  val rest = page.substringAfter("://")
  val kept = query.split('&').filter { it.isNotEmpty() && !Regex("(utm_.*|gclid|fbclid)(=.*)?", RegexOption.IGNORE_CASE).matches(it) }
  val hash = url.substringAfter('#', "")
  return "$scheme://".lowercase() + rest.substringBefore('/').lowercase() + ("/" + rest.substringAfter('/', "")).trimEnd('/') + kept.joinToString("&", "?").takeIf { kept.isNotEmpty() }.orEmpty() + if (hash.isEmpty()) "" else "#$hash"
}
