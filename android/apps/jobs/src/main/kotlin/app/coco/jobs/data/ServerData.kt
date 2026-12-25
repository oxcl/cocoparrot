package app.coco.jobs.data

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Everything the app holds of the server, and taking changes back, which can touch any of it. */
class ServerData(private val seen: SeenStore, scope: CoroutineScope, io: CoroutineContext = Dispatchers.IO, private val api: () -> JobsApi) {
  val profile = ProfileRepository(seen, scope, io, api)
  val jobs = JobsRepository(seen, scope, io, api)
  val today = TodayRepository(seen, scope, io, jobs, api)
  val control = ControlRepository(seen, io, api)

  /** Takes [change] back, then shows what the server has now. Throws when the server refuses. */
  suspend fun undo(change: Change) {
    val refused = try {
      change.activity.forEach { api().undo(it) }
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      e
    }
    // What was undone stays undone when it can't be loaded right away.
    failure { profile.undone(change) }
    failure { jobs.undone(change) }
    failure { today.undone() }
    failure { control.undone() }
    refused?.let { throw it }
  }

  /** Signed out: nothing of the account stays on the phone. */
  fun clear() {
    profile.clear()
    jobs.clear()
    today.clear()
    control.clear()
    seen.clear()
  }
}
