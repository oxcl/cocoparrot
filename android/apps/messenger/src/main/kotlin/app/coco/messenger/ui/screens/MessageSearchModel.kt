package app.coco.messenger.ui.screens

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.coco.core.items.SearchFilters
import app.coco.core.search.AgenticSearch
import app.coco.core.search.CocoSearch
import app.coco.core.store.CocoStore
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.messageSearch
import app.coco.messenger.cloud.phoneContacts
import java.time.LocalDate

/**
 * The state of message search, kept while the app's screens change (so an AI search survives opening one of its
 * results): the chips, the normal search ([search]) and the agentic one ([agent]).
 */
class MessageSearchModel(application: Application) : AndroidViewModel(application) {
  private val context get() = getApplication<Application>()

  var filters by mutableStateOf(SearchFilters())
    private set

  /** Signed in to the cloud: the server is searched too, and AI search is offered. */
  var remote by mutableStateOf(false)
    private set

  var search by mutableStateOf(messageSearch(application, viewModelScope, remote = false))
    private set

  var agent by mutableStateOf<AgenticSearch?>(null)
    private set

  /** The text typed in the search box. */
  var query by mutableStateOf("")
    private set

  fun connect(registered: Boolean) {
    if (registered == remote) return
    remote = registered
    search.clear()
    agent?.reset()
    search = messageSearch(context, viewModelScope, registered)
    agent = if (!registered) null else AgenticSearch(
      scope = viewModelScope,
      client = Cloud.api(context).agent,
      people = { phoneContacts(context) },
      keep = { CocoStore.get(context).put(it) },
    )
    apply()
  }

  fun type(text: String) {
    query = text
    apply()
  }

  /** Leaving search: the text, the chips and any AI search go. */
  fun clear() {
    query = ""
    filters = SearchFilters()
    search.clear()
    agent?.reset()
  }

  fun choose(f: SearchFilters) {
    filters = f
    apply()
  }

  fun searchWithAi() {
    val wire = wire()
    val container = filters.container?.id
    agent?.start(wire, container, search.key(wire, container))
  }

  /** The typed text and the chips as the one query every search gets. */
  private fun wire() = filters.wire(query, LocalDate.now())

  private fun apply() {
    val wire = wire()
    val container = filters.container?.id
    agent?.follow(search.key(wire, container))
    search.onQuery(wire, container)
  }
}
