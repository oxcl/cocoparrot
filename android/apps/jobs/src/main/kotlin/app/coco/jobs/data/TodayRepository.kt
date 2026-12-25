package app.coco.jobs.data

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

/** Today as the server had it last ([known], null until anything is known), and the items being done right now ([going]). */
data class TodayState(private val known: Today? = null, val going: Set<String> = emptySet()) {
  /** What is there to see: an item is gone the moment it is done, and back in its place when that fails. */
  val shown: Today? = known?.run { copy(top = top.left(), todo = todo.left(), updates = updates.left()) }

  fun item(id: String): TodayItem? = known?.run { top + todo + updates }?.firstOrNull { it.id == id }

  /** The item was done. */
  fun without(id: String): TodayState = copy(known = known?.run { copy(top = top.filter { it.id != id }, todo = todo.filter { it.id != id }, updates = updates.filter { it.id != id }) })

  private fun List<TodayItem>.left() = filter { it.id !in going }
}

/**
 * What needs the owner now, as last seen (from [seen]) and refreshed from the server. Doing an item takes it away at
 * once; the server has the last word. Sent again, the same action is answered the same, so a retry does nothing twice.
 */
class TodayRepository(
  private val seen: SeenStore,
  private val scope: CoroutineScope,
  private val io: CoroutineContext = Dispatchers.IO,
  private val jobs: JobsRepository,
  private val api: () -> JobsApi,
) {
  private val _state = MutableStateFlow(TodayState())
  private val changes = Changes()

  val state: StateFlow<TodayState> = _state.asStateFlow()

  /** Shows what was last seen, then what the server says. Throws when it can't be reached. */
  suspend fun refresh() = withContext(io) {
    if (_state.value.shown == null) seen.get(TODAY, Today.serializer())?.let { kept -> _state.update { if (it.shown == null) it.copy(known = kept) else it } }
    show(changes.latest { api().today() })
  }

  /** The next to-dos, once those shown are done. */
  suspend fun more() = withContext(io) {
    val next = api().moreToday()
    changes.note()
    show(next)
  }

  // ---------------------------------------------------------------- Doing an item

  /** The owner's own words in place of an agent's draft. */
  suspend fun rewrite(item: TodayItem, text: String): Change = doing(item) { Change(api().rewrite(item.id, text).undoOrder) }

  /** The answer becomes material of [entryId], or about the owner in general (null). */
  suspend fun answer(item: TodayItem, text: String, entryId: String?): Change =
    doing(item) { Change(api().answer(item.id, text, entryId).undoOrder, entries = setOfNotNull(entryId)) }

  /** An action without words: `accept`, `drop`, `dismiss`, `done` or `retry`. */
  suspend fun act(item: TodayItem, action: String): Change = doing(item) { Change(api().act(item.id, action).undoOrder) }

  /** The owner sent the application [item] is about. */
  suspend fun submitted(item: TodayItem): Change = doing(item) { jobs.submitted(checkNotNull(item.job).id) }

  /** A change was taken back: shows what the server has now. */
  suspend fun undone() {
    changes.note()
    if (_state.value.shown != null) refresh()
  }

  /** Signed out: nothing is held any more. */
  fun clear() {
    changes.forget()
    _state.value = TodayState()
  }

  // ---------------------------------------------------------------- Internals

  private suspend fun doing(item: TodayItem, send: suspend () -> Change): Change {
    _state.update { it.copy(going = it.going + item.id) }
    try {
      val change = send()
      changes.note()
      _state.update { it.without(item.id) }
      scope.launch { failure { refresh() } }
      return change
    } catch (e: ApiException) {
      // Done on another device, or not needed since: it stays away then, and the server's words say why.
      if (e.status in OVERTAKEN && failure { refresh() } == null && _state.value.item(item.id) == null) throw Overtaken(reason(e))
      throw e
    } finally {
      _state.update { it.copy(going = it.going - item.id) }
    }
  }

  private fun show(today: Today) {
    _state.update { it.copy(known = today) }
    seen.put(TODAY, Today.serializer(), today)
  }

  private companion object {
    const val TODAY = "today"

    /** No such item, or not as it was. */
    val OVERTAKEN = setOf(404, 409)
  }
}
