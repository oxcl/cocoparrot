package app.coco.jobs.data

import app.coco.core.items.CocoQuery
import app.coco.core.items.TextFold
import app.coco.core.network.ApiException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Without an assistant: what can still be applied to, and what was applied to. */
const val FILTER_ACTIVE = "active"
const val FILTER_SUBMITTED = "submitted"

/** With one: the applications that are written or sent, and the jobs nobody wrote one for yet. */
const val FILTER_RUNNING = "running"
const val FILTER_COLLECTED = "collected"
const val FILTER_SKIPPED = "skipped"
const val FILTER_CLOSED = "closed"

/** The parts of the Jobs tab that show jobs of this status. [begun]: an application is being written for it. */
fun filtersOf(status: String, begun: Boolean): Set<String> = when (status) {
  SUBMITTED, INTERVIEW, OFFER -> setOf(FILTER_SUBMITTED, FILTER_RUNNING)
  READY -> setOf(FILTER_ACTIVE, FILTER_RUNNING)
  PREPARING -> setOf(FILTER_ACTIVE, if (begun) FILTER_RUNNING else FILTER_COLLECTED)
  SKIPPED -> setOf(FILTER_SKIPPED)
  REJECTED, CLOSED -> setOf(FILTER_CLOSED)
  else -> setOf(FILTER_ACTIVE, FILTER_COLLECTED)
}

/** Whether every word of [query] is in one of [texts], however they are spelled. */
fun matches(query: String, vararg texts: String?): Boolean {
  val text = TextFold.normalize(texts.joinToString("\n") { it.orEmpty() })
  return CocoQuery.parse(query).terms.all { it in text }
}

/** The jobs the Jobs tab shows: those of [filter] in which [query] is found, as far as they are loaded. */
@Serializable
data class JobList(
  val filter: String = FILTER_ACTIVE,
  val query: String = "",
  val jobs: List<JobSummary> = emptyList(),
  /** Where the next page starts; null when this is all. */
  val next: String? = null,
  val counts: Map<String, Int> = emptyMap(),
  /** The server answered for this filter and query, now or before. */
  val loaded: Boolean = false,
) {
  /** The parts one of these jobs is in when it has this status. */
  fun listing(status: String): Set<String> = filtersOf(status, begun = filter == FILTER_RUNNING)
}

/** A job that was [saved], and how to take that back. */
data class Added(val saved: SavedJob, val change: Change)

/**
 * The jobs on this phone: the list the Jobs tab shows and the jobs that were opened, as last seen (from [seen]) and
 * refreshed from where they are kept. Everything is saved there first, and every change can be undone ([JobsData.undo]).
 */
class JobsRepository(
  private val seen: Seen,
  private val scope: CoroutineScope,
  private val io: CoroutineContext = Dispatchers.IO,
  private val api: () -> JobsSource,
) {
  private val _list = MutableStateFlow(JobList())
  private val _details = MutableStateFlow<Map<String, Job>>(emptyMap())
  private val changes = Changes()

  val list: StateFlow<JobList> = _list.asStateFlow()

  /** The jobs that were opened, whole, by id. */
  val details: StateFlow<Map<String, Job>> = _details.asStateFlow()

  // ---------------------------------------------------------------- The list

  /** Shows [filter] and [query]: at once what is known of them, then what the server says. Throws when it can't be reached. */
  suspend fun show(filter: String, query: String = "") = withContext(io) {
    val now = _list.value
    if (now.filter != filter || now.query != query || !now.loaded) {
      val kept = seen.get(listKey(filter), JobList.serializer()) ?: JobList(filter)
      val terms = CocoQuery.parse(query).terms
      _list.value = if (terms.isEmpty()) kept.copy(query = query)
      else JobList(filter, query, kept.jobs.filter { matches(query, it.title, it.company, it.location, it.url) }, counts = now.counts)
    }
    refresh()
  }

  /** Loads what is shown again, as far as it was scrolled. */
  suspend fun refresh() = withContext(io) {
    val asked = _list.value
    val fresh = changes.latest {
      var page = api().jobs(asked.filter, asked.query)
      val jobs = page.jobs.toMutableList()
      while (page.next != null && jobs.size < asked.jobs.size) {
        page = api().jobs(asked.filter, asked.query, page.next)
        jobs += page.jobs
      }
      asked.copy(jobs = jobs.distinctBy { it.id }, next = page.next, counts = page.counts, loaded = true)
    }
    showing(asked) { fresh }
  }

  /** The next page, below what is there. */
  suspend fun more() = withContext(io) {
    val asked = _list.value
    val next = asked.next ?: return@withContext
    val page = api().jobs(asked.filter, asked.query, next)
    showing(asked) { now -> if (now.next == next) now.copy(jobs = (now.jobs + page.jobs).distinctBy { it.id }, next = page.next, counts = page.counts) else now }
  }

  /** Changes the list unless another filter or query was chosen since [asked]. */
  private fun showing(asked: JobList, edit: (JobList) -> JobList) {
    _list.update { if (it.filter == asked.filter && it.query == asked.query) edit(it) else it }
    keepList()
  }

  private fun keepList() {
    val now = _list.value
    if (now.loaded && now.query.isEmpty()) seen.put(listKey(now.filter), JobList.serializer(), now)
  }

  // ---------------------------------------------------------------- One job

  suspend fun refreshJob(id: String) = withContext(io) {
    if (id !in _details.value) seen.get(jobKey(id), Job.serializer())?.let { kept -> _details.update { if (id in it) it else it + (id to kept) } }
    try {
      put(changes.latest { api().job(id) })
    } catch (e: ApiException) {
      if (e.status == 404) {
        _details.update { it - id }
        seen.remove(jobKey(id))
      }
      throw e
    }
  }

  // ---------------------------------------------------------------- Changes

  /** Adds a job from its address or the text of its ad; an agent finds out the rest. The same job is never added twice. */
  suspend fun add(job: NewJob): Added {
    val answer = api().addJob(job)
    changes.note()
    withContext(io) { put(answer.value.job) }
    quietly { refresh() }
    return Added(answer.value, Change(answer.undoOrder, jobs = setOf(answer.value.job.id)))
  }

  /** Removes the jobs with everything on them: all of them, or none. */
  suspend fun delete(ids: Collection<String>): Change {
    val answer = api().deleteJobs(ids)
    changes.note()
    val gone = ids.toSet()
    withContext(io) {
      _list.update { now ->
        val counts = now.counts.toMutableMap()
        now.jobs.filter { it.id in gone }.forEach { job -> now.listing(job.status).forEach { f -> counts.computeIfPresent(f) { _, n -> n - 1 } } }
        now.copy(jobs = now.jobs.filter { it.id !in gone }, counts = counts)
      }
      keepList()
      _details.update { it - gone }
      gone.forEach { seen.remove(jobKey(it)) }
    }
    quietly { refresh() }
    return Change(answer.undoOrder, jobs = gone)
  }

  /** All of them, or none when the server refuses one; at most 100 at a time. */
  suspend fun setStatus(ids: Collection<String>, status: String, reason: String = ""): Change {
    val answer = api().setJobStatus(StatusChange(ids.toList(), status, reason.trim().ifEmpty { null }))
    moved(ids.toSet(), status, reason.trim())
    return Change(answer.undoOrder, jobs = ids.toSet())
  }

  /** The owner sent the application ([JobsSource.submitted]). */
  suspend fun submitted(id: String, sent: Sent? = null): Change {
    val answer = api().submitted(id, sent)
    moved(setOf(id), SUBMITTED, "")
    return Change(answer.undoOrder, jobs = setOf(id))
  }

  /** Changes the facts in [facts] and no others; a null empties one. */
  suspend fun save(id: String, facts: JsonObject): Change = changed(id, api().saveJob(id, facts)) { it }

  suspend fun addNote(jobId: String, noteId: String, text: String): Change =
    changed(jobId, changes.create(noteId, { api().addNote(jobId, NewNote(noteId, text)) }, { api().saveNote(noteId, text) })) { saved -> withNote(jobId, saved) }

  suspend fun saveNote(jobId: String, noteId: String, text: String): Change = changed(jobId, api().saveNote(noteId, text)) { saved -> withNote(jobId, saved) }

  suspend fun deleteNote(jobId: String, noteId: String): Change =
    changed(jobId, api().deleteNote(noteId)) { _details.value[jobId]?.let { job -> job.copy(notes = job.notes.filter { it.id != noteId }) } }

  suspend fun addPerson(jobId: String, person: Contact): Change =
    changed(jobId, changes.create(person.id, { api().addPerson(jobId, person) }, { api().savePerson(jobId, person) })) { withPerson(jobId, person) }

  suspend fun savePerson(jobId: String, person: Contact): Change = changed(jobId, api().savePerson(jobId, person)) { withPerson(jobId, person) }

  suspend fun deletePerson(jobId: String, id: String): Change =
    changed(jobId, api().deletePerson(jobId, id)) { _details.value[jobId]?.let { job -> job.copy(contacts = job.contacts.filter { it.id != id }) } }

  /** [change] was taken back: shows what the server has now. */
  suspend fun undone(change: Change) {
    changes.note()
    if (_list.value.loaded) refresh()
    // One that was added is gone with that.
    change.jobs.forEach { id -> if (id in _details.value) try { refreshJob(id) } catch (e: ApiException) { if (e.status != 404) throw e } }
  }

  /** Signed out: nothing is held any more. */
  fun clear() {
    changes.forget()
    _list.value = JobList()
    _details.value = emptyMap()
  }

  // ---------------------------------------------------------------- Internals

  /** Shows the new status at once; what follows from it (the next step, new work) is the server's to say. */
  private suspend fun moved(ids: Set<String>, status: String, reason: String) {
    changes.note()
    withContext(io) {
      _list.update { now ->
        val counts = now.counts.toMutableMap()
        val jobs = now.jobs.mapNotNull { job ->
          if (job.id !in ids) return@mapNotNull job
          now.listing(job.status).forEach { f -> counts.computeIfPresent(f) { _, n -> n - 1 } }
          now.listing(status).forEach { f -> counts.computeIfPresent(f) { _, n -> n + 1 } }
          job.copy(status = status, statusReason = reason).takeIf { now.filter in now.listing(status) }
        }
        now.copy(jobs = jobs, counts = counts)
      }
      keepList()
      ids.forEach { id -> _details.value[id]?.let { put(it.copy(status = status, statusReason = reason)) } }
    }
    quietly { refresh() }
    ids.filter { it in _details.value }.forEach { quietly { refreshJob(it) } }
  }

  private suspend fun <T> changed(jobId: String, answer: Changed<T>, show: (T) -> Job?): Change {
    changes.note()
    withContext(io) { show(answer.value)?.let(::put) }
    quietly { refresh() }
    quietly { refreshJob(jobId) }
    return Change(answer.undoOrder, jobs = setOf(jobId))
  }

  /** Not worth waiting for, or failing over. */
  private fun quietly(load: suspend () -> Unit) {
    scope.launch { failure { load() } }
  }

  private fun withNote(jobId: String, note: Note): Job? = _details.value[jobId]?.let { job ->
    job.copy(notes = if (job.notes.any { it.id == note.id }) job.notes.map { if (it.id == note.id) note else it } else job.notes + note)
  }

  /** Their own people come before those an assistant found. */
  private fun withPerson(jobId: String, person: Contact): Job? = _details.value[jobId]?.let { job ->
    job.copy(contacts = if (job.contacts.any { it.id == person.id }) job.contacts.map { if (it.id == person.id) person else it } else job.contacts.filter { it.own } + person + job.contacts.filter { !it.own })
  }

  private fun put(job: Job) {
    _details.update { it + (job.id to job) }
    seen.put(jobKey(job.id), Job.serializer(), job)
  }

  private companion object {
    fun listKey(filter: String) = "jobs:$filter"
    fun jobKey(id: String) = "job:$id"
  }
}
