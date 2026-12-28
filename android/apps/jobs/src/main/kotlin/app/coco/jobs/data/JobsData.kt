package app.coco.jobs.data

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** The jobs and what is to be done about them, wherever [source] keeps them, and taking changes back. */
open class JobsData(seen: Seen, scope: CoroutineScope, io: CoroutineContext = Dispatchers.IO, private val source: () -> JobsSource) {
  val jobs = JobsRepository(seen, scope, io, source)
  val today = TodayRepository(seen, scope, io, jobs, source)

  /** Takes [change] back, then shows what is there now. Throws when that is refused. */
  suspend fun undo(change: Change) {
    val refused = try {
      change.activity.forEach { source().undo(it) }
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      e
    }
    // What was undone stays undone when it can't be loaded right away.
    showAgain(change)
    refused?.let { throw it }
  }

  /** The application was sent, said from a job or from Today, which shows what is left. */
  suspend fun applied(jobId: String, sent: Sent): Change = jobs.submitted(jobId, sent).also { failure { today.undone() } }

  /** Loads what [change] touched. */
  protected open suspend fun showAgain(change: Change) {
    failure { jobs.undone(change) }
    failure { today.undone() }
  }
}

/** The jobs on this phone alone. */
class PhoneData(val tracker: Tracker, scope: CoroutineScope, io: CoroutineContext = Dispatchers.IO) : JobsData(NothingSeen, scope, io, { tracker })

/** Everything the app holds of the server. */
class ServerData(private val seen: SeenStore, scope: CoroutineScope, private val io: CoroutineContext = Dispatchers.IO, private val api: () -> JobsApi) : JobsData(seen, scope, io, api) {
  val profile = ProfileRepository(seen, scope, io, api)
  val control = ControlRepository(seen, io, api)
  val chat = ChatRepository(seen, scope, io, api) {
    failure { jobs.refresh() }
    failure { today.refresh() }
    failure { profile.refresh() }
  }

  /** The owner's own words in place of an assistant's draft. */
  suspend fun rewrite(item: TodayItem, text: String): Change = today.doing(item) { Change(api().rewrite(item.id, text).undoOrder) }

  /** The owner's words for a message. It stays on Today until they have sent it. */
  suspend fun writeMessage(item: TodayItem, text: String): Change = today.changing { Change(api().writeMessage(item.id, text).undoOrder) }

  /** The answer becomes material where the server finds that it belongs. */
  suspend fun answer(item: TodayItem, text: String): Change =
    today.doing(item) { api().answer(item.id, text).let { Change(it.undoOrder, entries = setOfNotNull(it.value.entryId)) } }

  /** The file of a job's CV. */
  suspend fun cvFile(jobId: String): ByteArray = api().cvPdf(jobId)

  private val _due = MutableStateFlow(emptyList<DueJob>())

  /** The jobs with days to be reminded of, as last seen. */
  val due: StateFlow<List<DueJob>> = _due.asStateFlow()

  /** Asks for [due] again; offline it stays as it was. */
  suspend fun refreshDue() = withContext(io) {
    val now = try { api().reminders() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    if (now != null) seen.put(DUE, DueJobs.serializer(), DueJobs(now))
    _due.value = now ?: seen.get(DUE, DueJobs.serializer())?.jobs.orEmpty()
  }

  override suspend fun showAgain(change: Change) {
    failure { profile.undone(change) }
    super.showAgain(change)
    failure { control.undone() }
  }

  /** Signed out: nothing of the account stays on the phone. */
  fun clear() {
    profile.clear()
    jobs.clear()
    today.clear()
    control.clear()
    chat.clear()
    _due.value = emptyList()
    seen.clear()
  }

  private companion object {
    const val DUE = "reminders"
  }
}
