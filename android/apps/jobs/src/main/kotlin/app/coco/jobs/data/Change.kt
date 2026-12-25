package app.coco.jobs.data

import app.coco.core.network.ApiException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A change that was saved: what undoing it takes ([activity], in the order to undo them) and which [entries] and [jobs] it touched. */
data class Change(val activity: List<Long>, val entries: Set<String> = emptySet(), val jobs: Set<String> = emptySet()) {
  val canUndo: Boolean get() = activity.isNotEmpty()

  /** Both, [later] having been made after this one. */
  operator fun plus(later: Change) = Change(later.activity + activity, entries + later.entries, jobs + later.jobs)
}

/** What a repository needs to know about its own changes, so that neither a slow answer nor a retry shows or makes a wrong one. */
class Changes {
  private val made = AtomicInteger()

  /** Things whose creation was sent without an answer coming back: they may exist already. */
  private val unsure: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** Something was changed: answers that were on their way are out of date. */
  fun note() {
    made.incrementAndGet()
  }

  fun forget() {
    note()
    unsure.clear()
  }

  /** Loads until nothing changed meanwhile, so that an old answer is never shown over a change. */
  suspend fun <T> latest(load: suspend () -> T): T {
    while (true) {
      val before = made.get()
      val answer = load()
      if (made.get() == before) return answer
    }
  }

  /**
   * Creates [id]. When an earlier try ended without an answer the server may have it already, as it was then: [post]
   * answers that one, and [put] brings it up to date.
   */
  suspend fun <T> create(id: String, post: suspend () -> Changed<T>, put: suspend () -> Changed<T>): Changed<T> {
    val again = !unsure.add(id)
    val created = try {
      post()
    } catch (e: ApiException) {
      if (!again && e.status in 400..499) unsure -= id
      throw e
    }
    val saved = if (again) put().let { it.copy(activity = created.activity + it.activity) } else created
    unsure -= id
    return saved
  }
}
