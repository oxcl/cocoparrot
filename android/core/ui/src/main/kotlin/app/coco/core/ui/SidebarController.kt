package app.coco.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.coco.core.common.KeyValueStore
import app.coco.core.model.SidebarResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

/**
 * The state behind every app's [ServerDrawer] (docs/SHARED.md §6): the server's sidebar (`GET …/views`), the
 * selected view (remembered across starts) and the last answer kept in [kv], so the drawer opens instantly and works
 * offline. Apps call [refresh] when the drawer opens, on push and on `kind=sync`, and [clear] on sign-out.
 */
class SidebarController(
  private val kv: KeyValueStore,
  /** The view selected at first, and again when the selected one disappears from the server's answer. */
  val defaultView: String,
  /** Drawn until the server has answered once (null: a spinner). */
  private val fallback: SidebarResponse? = null,
  private val fetch: suspend () -> SidebarResponse,
) {
  private val _sidebar = MutableStateFlow(stored() ?: fallback)
  val sidebar: StateFlow<SidebarResponse?> = _sidebar.asStateFlow()

  private val _selected = MutableStateFlow(kv.getString(KEY_SELECTED) ?: defaultView)
  val selected: StateFlow<String> = _selected.asStateFlow()

  fun select(id: String) {
    _selected.value = id
    kv.putString(KEY_SELECTED, id)
  }

  /**
   * Asks the server. An answer without groups is ignored; [accept] can also turn an answer down (messenger: a change
   * still on its way to the server would come back stale). If the selected view is gone (a removed phone line), the
   * default is selected. Throws when the server can't be reached; the last answer stays.
   */
  suspend fun refresh(accept: () -> Boolean = { true }): SidebarResponse? {
    val fresh = fetch()
    if (fresh.groups.isEmpty() || !accept()) return _sidebar.value
    set(fresh)
    if (fresh.view(_selected.value) == null && fresh.view(defaultView) != null) select(defaultView)
    return fresh
  }

  /** Changes the sidebar here before the server knows (e.g. one fewer unread when a conversation is read). */
  fun update(transform: (SidebarResponse) -> SidebarResponse) {
    _sidebar.update { it?.let(transform) }
    _sidebar.value?.let(::store)
  }

  /** Signed out: forget the answer and the selection. */
  fun clear() {
    kv.remove(KEY_RESPONSE, KEY_SELECTED)
    _sidebar.value = fallback
    _selected.value = defaultView
  }

  private fun set(s: SidebarResponse) {
    _sidebar.value = s
    store(s)
  }

  private fun store(s: SidebarResponse) = kv.putString(KEY_RESPONSE, json.encodeToString(SidebarResponse.serializer(), s))

  private fun stored(): SidebarResponse? =
    kv.getString(KEY_RESPONSE)?.let { runCatching { json.decodeFromString(SidebarResponse.serializer(), it) }.getOrNull() }

  companion object {
    const val KEY_RESPONSE = "sidebar.response"
    const val KEY_SELECTED = "sidebar.selected"
    private val json = Json { ignoreUnknownKeys = true }
  }
}

/** Refreshes the sidebar each time the drawer opens (offline: the last answer stays). */
@Composable
fun SidebarController.RefreshWhenOpen(open: Boolean) {
  LaunchedEffect(open) { if (open) runCatching { refresh() } }
}
