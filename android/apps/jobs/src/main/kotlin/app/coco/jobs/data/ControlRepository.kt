package app.coco.jobs.data

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

/** One thing of the server as it was last seen, kept under [key] and refreshed with [load]. */
class Held<T : Any>(
  private val seen: SeenStore,
  private val key: String,
  private val serializer: KSerializer<T>,
  private val io: CoroutineContext,
  private val load: suspend () -> T,
) {
  private val _state = MutableStateFlow<T?>(null)
  private val changes = Changes()

  /** Null until anything is known. */
  val state: StateFlow<T?> = _state.asStateFlow()

  suspend fun refresh() = withContext(io) {
    if (_state.value == null) seen.get(key, serializer)?.let { kept -> _state.compareAndSet(null, kept) }
    show(changes.latest(load))
  }

  /** What the server answered to a change. */
  suspend fun set(value: T) {
    changes.note()
    withContext(io) { show(value) }
  }

  fun clear() {
    changes.forget()
    _state.value = null
  }

  private fun show(value: T) {
    _state.value = value
    seen.put(key, serializer, value)
  }
}

/** History, newest first, page by page: [load] takes the `next` of the page before. */
class Feed(private val io: CoroutineContext, private val load: suspend (before: Long?) -> ActivityPage) {
  private val _state = MutableStateFlow<ActivityPage?>(null)

  /** What is loaded so far; null before the first answer. */
  val state: StateFlow<ActivityPage?> = _state.asStateFlow()

  /** From the newest on, as far as it was scrolled. */
  suspend fun refresh() = withContext(io) {
    val had = _state.value?.activity?.size ?: 0
    var page = load(null)
    val rows = page.activity.toMutableList()
    while (page.next != null && rows.size < had) {
      page = load(page.next)
      rows += page.activity
    }
    _state.value = ActivityPage(rows, page.next)
  }

  suspend fun more() = withContext(io) {
    val next = _state.value?.next ?: return@withContext
    val page = load(next)
    _state.update { now -> if (now?.next == next) ActivityPage(now.activity + page.activity, page.next) else now }
  }
}

/** Everything of the Control tab: the history, the search, the agents, the settings and the phones. */
class ControlRepository(private val seen: SeenStore, private val io: CoroutineContext = Dispatchers.IO, private val api: () -> JobsApi) {
  private val searchHeld = Held(seen, "search", Search.serializer(), io) { api().search() }
  private val settingsHeld = Held(seen, "settings", Settings.serializer(), io) { api().settings() }
  private val agentsHeld = Held(seen, "agents", AgentsResponse.serializer(), io) { AgentsResponse(api().agents()) }
  private val phonesHeld = Held(seen, "phones", DevicesResponse.serializer(), io) { DevicesResponse(api().devices()) }
  private val latestHeld = Held(seen, "activity", ActivityPage.serializer(), io) { api().activity() }
  private val meHeld = Held(seen, "me", Me.serializer(), io) { api().me() }
  private val held = listOf(meHeld, searchHeld, settingsHeld, agentsHeld, phonesHeld, latestHeld)
  private val changes = Changes()
  private val feeds = ConcurrentHashMap<Pair<String, String?>, Feed>()
  private val _rows = MutableStateFlow<Map<Long, Activity>>(emptyMap())
  private val _runs = MutableStateFlow<Map<String, Run>>(emptyMap())
  private val _newKey = MutableStateFlow<CreatedAgent?>(null)

  val me: StateFlow<Me?> = meHeld.state
  val search: StateFlow<Search?> = searchHeld.state
  val settings: StateFlow<Settings?> = settingsHeld.state
  val agents: StateFlow<AgentsResponse?> = agentsHeld.state
  val phones: StateFlow<DevicesResponse?> = phonesHeld.state

  /** The newest of the history. */
  val latest: StateFlow<ActivityPage?> = latestHeld.state

  /** Rows of the history that were opened, by id. */
  val rows: StateFlow<Map<Long, Activity>> = _rows.asStateFlow()
  val runs: StateFlow<Map<String, Run>> = _runs.asStateFlow()

  /** An agent just made, with its key: shown until the owner is done with it, and only in memory, never written down. */
  val newKey: StateFlow<CreatedAgent?> = _newKey.asStateFlow()

  suspend fun refreshMe() = meHeld.refresh()
  suspend fun refreshLatest() = latestHeld.refresh()
  suspend fun refreshSearch() = searchHeld.refresh()
  suspend fun refreshSettings() = settingsHeld.refresh()
  suspend fun refreshAgents() = agentsHeld.refresh()
  suspend fun refreshPhones() = phonesHeld.refresh()

  // ---------------------------------------------------------------- History

  /** The history narrowed to [filter], or to one run. */
  fun feed(filter: String = "all", runId: String? = null): Feed =
    feeds.getOrPut(filter to runId) { Feed(io) { before -> api().activity(filter, runId = runId, before = before) } }

  /** [row] is about to be shown on its own. */
  fun open(row: Activity) = _rows.update { it + (row.id to row) }

  /** Loads one row: the first of those older than the next number. */
  suspend fun refreshRow(id: Long) = withContext(io) {
    open(api().activity(before = id + 1).activity.firstOrNull { it.id == id } ?: error("It isn't in the history"))
  }

  suspend fun refreshRun(id: String) = withContext(io) {
    val run = api().run(id)
    _runs.update { it + (id to run) }
  }

  /** What agents read before they start; with [agentId], exactly as that agent reads it. */
  suspend fun guide(agentId: String?): String = api().guide(agentId)

  // ---------------------------------------------------------------- Changes

  /** Changes the fields in [fields] and no others. */
  suspend fun saveSearchLists(fields: JsonObject): Change = api().saveSearchLists(fields).let { searchHeld.set(it.value.copy(payHints = search.value?.payHints.orEmpty())); Change(it.undoOrder) }

  suspend fun saveSearch(search: SavedSearch, isNew: Boolean): Change {
    val saved = if (isNew) changes.create(search.id, { api().addSearch(search) }, { api().saveSearch(search) }) else api().saveSearch(search)
    onSearches { list -> if (list.any { it.id == search.id }) list.map { if (it.id == search.id) saved.value else it } else list + saved.value }
    return Change(saved.undoOrder)
  }

  /** Shows it at once, and as it was when the server refuses. */
  suspend fun switchSearch(id: String, on: Boolean) {
    suspend fun show(on: Boolean) = onSearches { list -> list.map { if (it.id == id) it.copy(enabled = on) else it } }
    show(on)
    try {
      api().switchSearch(id, on)
    } catch (e: Exception) {
      withContext(NonCancellable) { show(!on) }
      throw e
    }
  }

  suspend fun deleteSearch(id: String): Change = api().deleteSearch(id).let { done -> onSearches { list -> list.filter { it.id != id } }; Change(done.undoOrder) }

  private suspend fun onSearches(edit: (List<SavedSearch>) -> List<SavedSearch>) {
    search.value?.let { searchHeld.set(it.copy(searches = edit(it.searches))) }
  }

  suspend fun saveSettings(fields: JsonObject): Change = api().saveSettings(fields).let { settingsHeld.set(it.value); Change(it.undoOrder) }

  // Not kept on the phone: they hold a secret, or are only read.
  suspend fun websiteHook(): WebsiteHook = api().websiteHook()

  suspend fun saveWebsiteHook(url: String): WebsiteHook = api().saveWebsiteHook(url)

  suspend fun sendToWebsite(): WebsiteHook = api().sendToWebsite()

  suspend fun connecting(): Connecting = api().connecting()

  /** Makes an agent; [newKey] then holds its key. */
  suspend fun addAgent(agent: AgentChange) {
    _newKey.value = api().addAgent(agent)
    failure { refreshAgents() }
  }

  fun forgetKey() {
    _newKey.value = null
  }

  suspend fun saveAgent(id: String, agent: AgentChange) {
    api().saveAgent(id, agent)
    failure { refreshAgents() }
  }

  suspend fun revokeAgent(id: String) {
    api().revokeAgent(id)
    failure { refreshAgents() }
  }

  suspend fun removePhone(id: String) {
    api().removeDevice(id)
    failure { refreshPhones() }
  }

  /** Something was taken back: shows what the server has now. */
  suspend fun undone() {
    if (search.value != null) refreshSearch()
    if (settings.value != null) refreshSettings()
  }

  /** Signed out: nothing is held any more. */
  fun clear() {
    held.forEach { it.clear() }
    changes.forget()
    feeds.clear()
    _rows.value = emptyMap()
    _runs.value = emptyMap()
    _newKey.value = null
  }
}
