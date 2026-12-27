package app.coco.jobs.data

import kotlinx.serialization.json.JsonObject

/**
 * Where jobs, and what is to be done about them, are kept: the person's server ([JobsApi]) or this phone alone ([Tracker]).
 * The shapes and the words for statuses are the same (docs/jobs/API.md), so the same screens show both.
 */
interface JobsSource {
  /** [filter]: `active`, `submitted`, `skipped` or `closed`. */
  suspend fun jobs(filter: String, query: String = "", cursor: String? = null): JobsPage

  suspend fun addJob(job: NewJob): Changed<SavedJob>

  /** Throws an ApiException with 404 when there is no such job. */
  suspend fun job(id: String): Job

  /** Only the fields in [changes] change; a null empties one. */
  suspend fun saveJob(id: String, changes: JsonObject): Changed<Job>

  suspend fun setJobStatus(change: StatusChange): Changed<StatusChanged>

  /** The application was sent, as [sent] says; null: just now, and to be followed up as is usual where the jobs are kept. */
  suspend fun submitted(jobId: String, sent: Sent? = null): Changed<Unit>

  /** Removes these jobs with everything on them. */
  suspend fun deleteJobs(ids: Collection<String>): Changed<Unit>

  suspend fun addNote(jobId: String, note: NewNote): Changed<Note>

  suspend fun saveNote(id: String, text: String): Changed<Note>

  suspend fun deleteNote(id: String): Changed<Unit>

  /** Somebody the person knows at a job. */
  suspend fun addPerson(jobId: String, person: Contact): Changed<Unit>

  suspend fun savePerson(jobId: String, person: Contact): Changed<Unit>

  suspend fun deletePerson(jobId: String, id: String): Changed<Unit>

  suspend fun today(): Today

  /** The next batch, once the current one is empty. */
  suspend fun moreToday(): Today

  /** The actions without words, by the item's type. */
  suspend fun act(itemId: String, action: String): Changed<Unit>

  suspend fun undo(activityId: Long): Changed<Unit>
}
