package app.coco.messenger.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.coco.core.onboarding.rememberAccess
import app.coco.core.onboarding.rememberFeature
import app.coco.messenger.ui.AiSearching
import app.coco.messenger.ui.ForContacts
import app.coco.core.items.CocoItem
import app.coco.core.items.FilterContainer
import app.coco.core.items.TextFold
import app.coco.core.search.AgentHit
import app.coco.core.search.AgentState
import app.coco.core.search.Tier
import app.coco.core.ui.AgentResults
import app.coco.core.ui.AiSearchRow
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.RowMark
import app.coco.core.ui.CocoPagedList
import app.coco.core.ui.LoadingFooter
import app.coco.core.ui.NothingFound
import app.coco.core.ui.SearchFilterBar
import app.coco.core.ui.SearchInputBar
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.agentPreview
import app.coco.core.ui.highlighted
import app.coco.core.ui.snippetAround
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.PhoneSmsIndex
import app.coco.messenger.cloud.canReadContacts
import app.coco.messenger.cloud.contactSuggestions
import app.coco.messenger.data.contactName
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Message search results for the typed text and the chips (see [messageSearch], the shared core:search ladder): this phone
 * first (cached conversations and its own SMS, instant), then the server's index, page by page as you scroll. Results
 * never move; editing the query keeps those that still match in place and appends new ones. Matches are highlighted
 * with the shared folding. "Search with AI" replaces them with an agentic search; without a server or AI it says what it takes ([onSetUp]). The query itself is
 * typed in [SearchTopBar].
 */
@Composable
fun SearchResults(onOpen: (CocoItem) -> Unit, onSetUp: () -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val model = viewModel<MessageSearchModel>()
  val query = model.query
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val search = model.search
  val state by search.state.collectAsStateWithLifecycle()
  val agent = model.agent
  val agentState by (agent?.state ?: idle).collectAsStateWithLifecycle()
  val aiAvailable by (agent?.available ?: unavailable).collectAsStateWithLifecycle()
  val lines by Cloud.lines.collectAsStateWithLifecycle()
  val multiLine = lines.size > 1
  val focus = LocalFocusManager.current

  LaunchedEffect(Unit) { PhoneSmsIndex.refresh(context.applicationContext) } // fresh copy of this phone's SMS for the next keystroke
  LaunchedEffect(registered) { model.connect(registered) }
  // Leaving search stops a run that has found nothing yet. What was found is kept for coming back from a message, and
  // the run goes on meanwhile.
  DisposableEffect(agent) {
    onDispose {
      if ((agent?.state?.value as? AgentState.Running)?.hits?.isEmpty() == true && context.findActivity()?.isChangingConfigurations != true) agent.reset()
    }
  }
  BackHandler(enabled = agentState != AgentState.Idle) { agent?.reset() }

  if (agent != null && agentState != AgentState.Idle) {
    AgentResults(agentState, onStop = agent::stop, onClose = agent::reset, onRetry = agent::retry, modifier = modifier) { hit ->
      SearchResultRow(hit.item, emptyList(), line = hit.item.containerName.takeIf { multiLine && it.isNotEmpty() }, ai = hit, onClick = { onOpen(hit.item) })
    }
    return
  }

  // "Search with AI" once the normal search has finished; it needs words to go by.
  val searchWithAi = rememberFeature(AiSearching, onSetUp) { model.searchWithAi() }
  val askAi = if ((agent == null || aiAvailable) && state.settled && query.isNotBlank()) {
    { focus.clearFocus(); searchWithAi() }
  } else null

  CocoPagedList(
    items = state.results,
    key = { it.key },
    modifier = modifier,
    hasMore = !state.done,
    loadingMore = false,
    onLoadMore = search::loadMore,
    contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp),
    header = {
      if (askAi != null && state.results.isNotEmpty()) item(key = "ai") { AiSearchRow(askAi) }
    },
    footer = {
      item(key = "footer") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
          when {
            !state.active -> Text(
              if (model.remote) "Search all your phones' messages: words, names, numbers" else "Search this phone's messages",
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(16.dp),
            )
            state.running != null -> LoadingFooter(if (state.running == Tier.Index.wire) "Searching the server…" else "Searching…")
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
              state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
              if (state.settled && state.results.isEmpty()) NothingFound(askAi)
            }
          }
        }
      }
    },
  ) { hit ->
    val words = remember(state.query) { search.parse(state.query).words }
    SearchResultRow(hit, words, line = hit.containerName.takeIf { multiLine && it.isNotEmpty() }, onClick = { onOpen(hit) })
  }
}

private val idle = MutableStateFlow<AgentState>(AgentState.Idle)
private val unavailable = MutableStateFlow(false)

private fun Context.findActivity(): Activity? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()

/** The top of the Search tab: the query box, which takes the focus and raises the keyboard when someone wants to [type], over the filter chips. */
@Composable
fun SearchTopBar(type: Boolean, onTyping: () -> Unit) {
  val context = LocalContext.current
  val model = viewModel<MessageSearchModel>()
  val lines by Cloud.lines.collectAsStateWithLifecycle()
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val focus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current
  // The Line chip needs the lines, which nothing may have asked for yet.
  LaunchedEffect(registered) { if (registered) runCatching { Cloud.refreshLines(context) } }
  LaunchedEffect(type) {
    if (type) {
      focus.requestFocus()
      keyboard?.show()
      onTyping()
    }
  }
  Column {
    SearchInputBar(
      query = model.query,
      onQueryChange = model::type,
      placeholder = "Search messages",
      leading = { Icon(Icons.Outlined.Search, null, Modifier.padding(horizontal = 12.dp)) },
      onSubmit = { keyboard?.hide() },
      onClear = {
        model.type("")
        focus.requestFocus()
      },
      focusRequester = focus,
    )
    SearchFilterBar(
      filters = model.filters,
      onChange = model::choose,
      contacts = { contactSuggestions(context.applicationContext, it) },
      modifier = Modifier.padding(bottom = 4.dp),
      containers = lines.map { FilterContainer(it.id.toString(), it.name) },
      containerLabel = "Line",
      contactsExtra = { refresh -> ContactsPermission(refresh) },
    )
  }
}

/** In the contact chooser: asking for the phone's contacts, so people can be picked by name. */
@Composable
private fun ContactsPermission(onGranted: () -> Unit) {
  val context = LocalContext.current
  var granted by remember { mutableStateOf(canReadContacts(context)) }
  val ask = rememberAccess(ForContacts) {
    granted = true
    onGranted()
  }
  if (!granted) SecondaryButton(onClick = ask) { Text("Show names from your contacts") }
}

@Composable
private fun SearchResultRow(hit: CocoItem, words: List<String>, line: String?, onClick: () -> Unit, ai: AgentHit? = null) {
  val context = LocalContext.current
  val accent = MaterialTheme.colorScheme.primary
  val mark = MaterialTheme.colorScheme.primaryContainer
  val name = contactName(hit.who)
  val title = remember(hit.key, name, words) { highlighted(name, TextFold.highlights(name, words), accent, mark) }
  val prefix = if (hit.fromMe) "You: " else ""
  // An AI result shows the preview the search chose (no "You:" before words the AI wrote).
  val snippet = remember(hit.key, words, ai, accent) {
    if (ai != null) agentPreview(ai, accent, mark, if (ai.written) "" else prefix)
    else {
      val (text, ranges) = snippetAround(hit.snippet, TextFold.highlights(hit.snippet, words))
      highlighted(prefix + text, ranges.map { (it.first + prefix.length)..(it.last + prefix.length) }, accent, mark)
    }
  }
  CocoListRow(
    title = title,
    time = formatTime(context, hit.date),
    onClick = onClick,
    labels = listOfNotNull(line),
    snippet = snippet,
    snippetMaxLines = if (ai != null) 4 else 3,
    snippetLeading = if (ai?.written != true) null else ({ RowMark(Icons.Outlined.AutoAwesome, "Written by AI", MaterialTheme.colorScheme.primary) }),
  )
}
