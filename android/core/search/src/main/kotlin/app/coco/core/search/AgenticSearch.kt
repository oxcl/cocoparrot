package app.coco.core.search

import app.coco.core.items.CocoItem
import app.coco.core.network.ApiException
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where an agentic search stands. Anything but [Idle] is shown instead of the normal results. */
sealed interface AgentState {
  /** What was found, also while the search goes on. */
  val hits: List<AgentHit> get() = emptyList()

  data object Idle : AgentState
  /** [step] is what the assistant is doing now. */
  data class Running(val step: String, override val hits: List<AgentHit> = emptyList()) : AgentState
  data class Done(override val hits: List<AgentHit>, val note: String? = null) : AgentState
  data class Failed(val message: String, val canRetry: Boolean = true) : AgentState
}

/**
 * Agentic search (docs/SHARED.md §3): the person's words and filters given to the server's AI, which searches several
 * times and answers with real items. It only starts on [start], a tap; [follow] drops it when the query changes and
 * [reset] on back or leaving, which closes the connection so the server stops spending.
 */
class AgenticSearch(
  private val scope: CoroutineScope,
  private val client: AgentSearchClient,
  /** The people this phone knows by name, or none (no permission). */
  private val people: suspend () -> List<SearchPerson> = { emptyList() },
  /** What was found is kept on the phone like any search hit. */
  private val keep: (List<CocoItem>) -> Unit = {},
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  private val io: CoroutineDispatcher = Dispatchers.IO,
) {
  private val _state = MutableStateFlow<AgentState>(AgentState.Idle)
  val state: StateFlow<AgentState> = _state.asStateFlow()

  private val _available = MutableStateFlow(true)
  /** False once the server has said it has no AI: the button is not offered again. */
  val available: StateFlow<Boolean> = _available.asStateFlow()

  private var job: Job? = null
  private val generation = AtomicInteger()
  private var asked: Pair<String, String?>? = null
  /** What the shown run belongs to, as the screen compares queries. */
  private var key: Any? = null

  /** Searches for [q] (the wire query) in [container]; [key] is what [follow] compares. */
  fun start(q: String, container: String?, key: Any) {
    this.key = key
    asked = q to container
    run(q, container)
  }

  fun retry() {
    val (q, container) = asked ?: return
    run(q, container)
  }

  /** Ends a run under way: what it has found stays, and with nothing found it is back to the normal results. */
  fun stop() {
    val hits = (_state.value as? AgentState.Running)?.hits.orEmpty()
    if (hits.isEmpty()) return reset()
    generation.incrementAndGet()
    job?.cancel()
    _state.value = AgentState.Done(hits)
  }

  /** The screen's query is now [key]: an agentic search of another one is over. */
  fun follow(key: Any) {
    if (this.key != null && this.key != key) reset()
  }

  /** Back to the normal results; a run under way is stopped. */
  fun reset() {
    generation.incrementAndGet()
    job?.cancel()
    job = null
    key = null
    asked = null
    _state.value = AgentState.Idle
  }

  /** A new session (signed out): nothing of the old one remains. */
  fun forget() {
    reset()
    _available.value = true
  }

  private fun run(q: String, container: String?) {
    val mine = generation.incrementAndGet()
    job?.cancel()
    _state.value = AgentState.Running(STARTING)
    // A line that arrives after reset() must not bring the run back.
    fun update(change: (AgentState) -> AgentState) = _state.update { if (generation.get() == mine) change(it) else it }
    fun show(state: AgentState) = update { state }
    // What was found stays, however the run ends.
    fun fail(failed: AgentState.Failed) = update { if (it.hits.isEmpty()) failed else AgentState.Done(it.hits, "The search was interrupted, so there may be more.") }
    job = scope.launch {
      var finished = false
      try {
        withContext(io) {
          val known = runCatching { people() }.getOrElse { if (it is CancellationException) throw it else emptyList() }
          val request = AgentRequest(q, zone().wireName(), withinLimits(known).ifEmpty { null }, container)
          client.run(request) { event ->
            when (event) {
              is AgentEvent.Progress -> update { AgentState.Running(event.text, it.hits) }
              is AgentEvent.Found -> {
                runCatching { keep(event.hits.map { it.item }) }
                update { now -> AgentState.Running((now as? AgentState.Running)?.step ?: STARTING, (now.hits + event.hits).associateBy { it.item.key }.values.toList()) }
              }
              is AgentEvent.Result -> {
                finished = true
                runCatching { keep(event.hits.map { it.item }) }
                show(AgentState.Done(event.hits, event.note))
              }
              is AgentEvent.Failure -> {
                finished = true
                fail(failure(event.code, event.message))
              }
            }
          }
        }
        if (!finished) fail(AgentState.Failed("The connection was lost before the answer arrived."))
      } catch (e: CancellationException) {
        throw e
      } catch (e: ApiException) {
        if (e.status == 501 && generation.get() == mine) _available.value = false
        fail(if (e.isUnauthorized) AgentState.Failed("You are signed out. Sign in again.", canRetry = false) else failure(e.code, e.details?.let { e.message }))
      } catch (e: HttpRequestTimeoutException) {
        fail(failure("ai_timeout", null))
      } catch (e: IOException) {
        fail(AgentState.Failed("Can't reach the server."))
      } catch (e: Exception) {
        fail(failure("ai_failed", null))
      }
    }
  }

  private fun failure(code: String?, message: String?): AgentState.Failed = when (code) {
    "ai_off" -> AgentState.Failed("AI is off. You can turn it on in Coco Cloud.", canRetry = false)
    else -> AgentState.Failed(
      message?.takeIf { it.isNotBlank() && it != code } ?: when (code) {
        "ai_timeout" -> "The AI search took too long."
        "ai_unavailable" -> "The AI isn't answering right now."
        else -> "The AI search didn't work."
      },
    )
  }

  companion object {
    const val STARTING = "Thinking…"

    /** [people] cut down to what the server takes (3000 entries, 20 addresses each, 200 characters a text, 1 MB). */
    fun withinLimits(people: List<SearchPerson>): List<SearchPerson> {
      var bytes = 0
      return people.asSequence().take(3000)
        .map { p -> SearchPerson(p.name.take(200), p.addresses.filter { it.length <= 200 }.take(20)) }
        .filter { p -> p.addresses.isNotEmpty() }
        .takeWhile { p -> (bytes + p.name.toByteArray().size + p.addresses.sumOf { it.toByteArray().size + 3 } + 30).also { bytes = it } <= 800_000 }
        .toList()
    }
  }
}
