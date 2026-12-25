package app.coco.core.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One page of results from a search pass; [next] is the cursor for the following page (null = no more). */
data class SearchPage<T>(val items: List<T>, val next: String? = null)

/**
 * One source of results, run in order after the passes before it. [auto] passes run while typing (after [delayMs]
 * without a keystroke); the others run when the query is submitted (keyboard search key). A pass that returns a
 * cursor is paged further by [AppendOnlySearch.loadMore].
 */
class SearchPass<T>(
  val name: String,
  val auto: Boolean = true,
  val delayMs: Long = 0,
  /** Message shown when this pass fails (the results so far stay). */
  val errorMessage: String = "Search failed",
  val fetch: suspend (query: String, cursor: String?) -> SearchPage<T>,
)

data class SearchState<T>(
  val query: String = "",
  val results: List<T> = emptyList(),
  /** Name of the pass currently fetching, or null. */
  val running: String? = null,
  /** The passes that were started for this query have all finished (more may still be paged in, or run on submit). */
  val settled: Boolean = false,
  /** Every pass that applies has finished and nothing more can be paged in. */
  val done: Boolean = false,
  val error: String? = null,
  /** Something is being searched for: words, or a choice beside them. */
  val active: Boolean = false,
)

/**
 * Search results that never move once shown, the rule every app follows: local results appear instantly, server results
 * are appended after them page by page, and nothing is re-sorted. Editing the query keeps the results that still match
 * ([stillMatches]; null = drop everything) in their places and appends the new ones. [CocoSearch] builds the shared
 * tier ladder on it.
 *
 * Generic over the result type; [key] identifies a result across passes (duplicates are dropped).
 */
class AppendOnlySearch<T>(
  private val scope: CoroutineScope,
  private val passes: List<SearchPass<T>>,
  private val key: (T) -> Any,
  /** The query as compared between keystrokes: an edit that normalizes the same does nothing. */
  private val normalize: (String) -> Any = { it.trim() },
  /** Whether a shown result still matches a new query; null drops every result on each edit. */
  private val stillMatches: ((query: String, item: T) -> Boolean)? = null,
) {
  private val _state = MutableStateFlow(SearchState<T>())
  val state: StateFlow<SearchState<T>> = _state.asStateFlow()

  private val seen = HashSet<Any>()
  private var job: Job? = null
  private var normalized: Any? = null
  /** Pass index → cursor for its next page, for the passes that have one. */
  private val cursors = HashMap<Int, String>()
  private var submitted = false
  /** Runs of passes started for this query and not finished yet. */
  private var runs = 0

  /** [always]: search even without words, because something beside the query (a line, an account) narrows it. */
  fun onQuery(query: String, always: Boolean = false) {
    val n = normalize(query)
    if (n == normalized) {
      _state.update { it.copy(query = query) }
      return
    }
    normalized = n
    job?.cancel()
    cursors.clear()
    submitted = false
    runs = 0
    if (query.isBlank() && !always) {
      seen.clear()
      _state.value = SearchState()
      return
    }
    val kept = stillMatches?.let { m -> _state.value.results.filter { m(query, it) } }.orEmpty()
    seen.clear()
    kept.forEach { seen += key(it) }
    _state.value = SearchState(query = query, results = kept, active = true)
    run(query, passes.indices.filter { passes[it].auto })
  }

  /** The keyboard's search key: also runs the passes that only run on submit. */
  fun submit() {
    val q = _state.value.query
    if (!_state.value.active || submitted) return
    submitted = true
    val manual = passes.indices.filter { !passes[it].auto }
    if (manual.isEmpty()) return
    val previous = job
    runs++
    _state.update { it.copy(settled = false) }
    job = scope.launch {
      previous?.join() // after the automatic passes, so the order on screen stays local → server → submit-only
      runPasses(q, manual)
    }
  }

  /** The list neared its end: the next page of the last pass that has one. */
  fun loadMore() {
    if (job?.isActive == true) return
    val q = _state.value.query
    val index = cursors.keys.maxOrNull() ?: return
    val cursor = cursors[index] ?: return
    job = scope.launch { fetch(q, index, cursor) }
  }

  fun clear() = onQuery("")

  private fun run(query: String, indices: List<Int>) {
    runs++
    job = scope.launch { runPasses(query, indices) }
  }

  private suspend fun runPasses(query: String, indices: List<Int>) {
    for (i in indices) {
      val pass = passes[i]
      if (pass.delayMs > 0) delay(pass.delayMs)
      fetch(query, i, null)
    }
    finishIfDone()
    runs--
    if (runs == 0) _state.update { it.copy(settled = true) }
  }

  private suspend fun fetch(query: String, index: Int, cursor: String?) {
    val pass = passes[index]
    _state.update { it.copy(running = pass.name) }
    try {
      val page = pass.fetch(query, cursor)
      if (page.next != null) cursors[index] = page.next else cursors.remove(index)
      append(page.items)
      _state.update { it.copy(error = null) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      cursors.remove(index)
      _state.update { it.copy(error = pass.errorMessage) }
    } finally {
      _state.update { if (it.running == pass.name) it.copy(running = null) else it }
    }
    if (cursor != null) finishIfDone()
  }

  private fun finishIfDone() {
    val pendingManual = !submitted && passes.any { !it.auto }
    _state.update { it.copy(done = cursors.isEmpty() && !pendingManual) }
  }

  /** A pass's answer is trusted for its query (a server may match on text this phone doesn't have): only duplicates drop. */
  private fun append(items: List<T>) {
    val fresh = items.filter { seen.add(key(it)) }
    if (fresh.isNotEmpty()) _state.update { it.copy(results = it.results + fresh) }
  }
}
