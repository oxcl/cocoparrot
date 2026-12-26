package app.coco.jobs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.ActionBar
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.ItemCard
import app.coco.core.ui.MenuField
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.StepProgress
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.Tones
import app.coco.jobs.EditSearch
import app.coco.jobs.EditSearchList
import app.coco.jobs.OpenSearchLists
import app.coco.jobs.data.Change
import app.coco.jobs.data.PayHint
import app.coco.jobs.data.SavedSearch
import app.coco.jobs.data.failure
import app.coco.jobs.data.newId
import kotlinx.coroutines.launch

/** What the agents look for: a card per search with its switch. What holds for all of them has a page of its own. */
@Composable
fun SearchScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val search by control.search.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) { control.refreshSearch() }
  ListScreen("Search", onBack, error) {
    val now = search
    if (now == null) {
      if (error == null) item { Hint("Loading…") }
      return@ListScreen
    }
    if (now.searches.isEmpty()) {
      item { NoSearches(Modifier.fillParentMaxHeight(0.85f)) { go(EditSearch()) } }
      return@ListScreen
    }
    item { AddSearch(Modifier.fillMaxWidth()) { go(EditSearch()) } }
    items(now.searches.size, key = { now.searches[it].id }) { i ->
      val s = now.searches[i]
      SearchCard(s, { go(EditSearch(s.id)) }) { on -> scope.launch { failure { control.switchSearch(s.id, on) }?.let { undo.tell("Not changed: $it", problem = true) } } }
    }
    item { Hint("Your agents read this at the start of every run. A search that is off is left alone.", Modifier.padding(horizontal = 4.dp)) }
    item { ItemCard("More options", { go(OpenSearchLists) }, Modifier.padding(top = 16.dp), snippet = "Companies to watch, where to look and what to avoid, for all your searches") }
  }
}

@Composable
private fun AddSearch(modifier: Modifier = Modifier, onAdd: () -> Unit) = PrimaryButton(onAdd, modifier, icon = Icons.Outlined.Add) { Text("Add a search") }

@Composable
private fun NoSearches(modifier: Modifier, onAdd: () -> Unit) = Column(
  modifier.fillMaxWidth().padding(horizontal = 24.dp),
  verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
) {
  Text("No searches yet", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
  Text(
    "Tell your agents what to look for, like “IT jobs in Germany” or “Remote jobs anywhere in the world”.",
    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
  )
  AddSearch(Modifier.padding(top = 8.dp), onAdd)
}

/** The lists that hold for every search. */
@Composable
fun SearchListsScreen(go: (NavKey) -> Unit, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val search by control.search.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) { control.refreshSearch() }
  ListScreen("For all searches", onBack, error) {
    val now = search ?: return@ListScreen
    item { Hint("All of these are optional.", Modifier.padding(horizontal = 4.dp)) }
    SEARCH_LISTS.forEach { field -> item { FieldCard(field, now.list(field.id).joinToString("\n")) { go(EditSearchList(field.id)) } } }
  }
}

@Composable
private fun SearchCard(s: SavedSearch, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit) = PaddedCard(onClick = onOpen) {
  val title = searchTitle(s)
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.run { if (s.enabled) onSurface else onSurfaceVariant })
      if (s.title.isNotEmpty()) Hint(searchSentence(s))
      mustHaves(s).forEach { Hint(it) }
      // Its beginning: the whole note is a tap away.
      if (s.note.isNotEmpty()) Text(s.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Switch(s.enabled, onSwitch, Modifier.semantics { contentDescription = title })
  }
}

/**
 * Adding a search, one question at a time, ending in the whole of it in a sentence. Changing one opens that end, and a tap
 * on a part goes to its question alone and back.
 */
@Composable
fun SearchWizardScreen(searchId: String?, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val known by control.search.collectAsStateWithLifecycle()
  LaunchedEffect(known == null) { if (known == null) failure { control.refreshSearch() } }
  val now = known
  val existing = rememberOpened(now?.searches?.firstOrNull { it.id == searchId })
  if (now == null || (searchId != null && existing == null)) return FormScaffold("Search", onBack) { Hint(if (now == null) "Loading…" else "It isn't here any more.") }
  Wizard(existing, now.payHints, now.searches.filter { it.id != searchId }, onBack)
}

@Composable
private fun Wizard(existing: SavedSearch?, hints: List<PayHint>, others: List<SavedSearch>, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val isNew = existing == null
  var form by rememberDraft(SearchForm.serializer()) { SearchForm.of(existing ?: SavedSearch(newId())) }
  var step by rememberSaveable { mutableStateOf(if (isNew) SearchStep.KIND else SearchStep.CHECK) }
  /** One question was opened from the end, and leads back there. */
  var alone by rememberSaveable { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun next() {
    form.problem()?.let { error = it; return }
    error = null
    form = form.taken()
    step = if (alone) SearchStep.CHECK else SearchStep.entries[step.ordinal + 1]
    alone = false
  }

  fun back() {
    // An amount that can't be read isn't taken along.
    if (form.problem() != null) form = form.copy(amount = "")
    error = null
    form = form.taken()
    step = if (alone) SearchStep.CHECK else SearchStep.entries[step.ordinal - 1]
    alone = false
  }

  fun finish(done: String, failed: String, change: suspend () -> Change) {
    busy = true
    error = null
    scope.launch {
      error = failure { undo.offer(done, change()); onBack() }?.let { "$failed: $it" }
      busy = false
    }
  }

  val canStepBack = alone || (isNew && step != SearchStep.KIND)
  BackHandler(enabled = canStepBack) { back() }
  CocoScaffold(
    topBar = { CocoTopBar(if (isNew) "New search" else "Change the search", { if (canStepBack) back() else onBack() }) },
    snackbarHost = { undo.Host() },
    bottomBar = {
      ActionBar {
        if (canStepBack) SecondaryButton({ back() }, Modifier.weight(1f), enabled = !busy) { Text("Back") }
        if (step == SearchStep.CHECK) PrimaryButton(
          { form.taken().let { f -> form = f; finish(if (isNew) "Search added" else "Search saved", "Not saved") { control.saveSearch(f.search, isNew) } } },
          Modifier.weight(2f), enabled = !busy,
        ) { Text(if (busy) "Saving…" else if (isNew) "Add this search" else "Save") }
        else PrimaryButton({ next() }, Modifier.weight(2f)) { Text(if (alone) "Done" else "Next") }
      }
    },
  ) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
      if (isNew && !alone) StepProgress(step.ordinal + 1, SearchStep.entries.size, Modifier.padding(horizontal = 16.dp))
      AnimatedContent(
        step,
        Modifier.weight(1f),
        transitionSpec = {
          val way = if (targetState.ordinal >= initialState.ordinal) 1 else -1
          (slideInHorizontally(tween(220)) { way * it / 4 } + fadeIn(tween(220))) togetherWith (slideOutHorizontally(tween(220)) { -way * it / 4 } + fadeOut(tween(120)))
        },
        label = "step",
      ) { shown ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
          Text(shown.question, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
          error?.let { NoticeCard(it, tone = Tones.Red) }
          val change = { f: SearchForm -> form = f; error = null }
          when (shown) {
            SearchStep.KIND -> KindStep(form, others, change)
            SearchStep.WHERE -> WhereStep(form, others, change)
            SearchStep.MUST -> MustStep(form, hints, change)
            SearchStep.CHECK -> CheckStep(form, change) { alone = true; step = it }
          }
          if (shown == SearchStep.CHECK && existing != null) SecondaryButton(
            { finish("Search deleted", "Not deleted") { control.deleteSearch(existing.id) } }, Modifier.fillMaxWidth(), enabled = !busy, danger = true,
          ) { Text("Delete this search") }
        }
      }
    }
  }
}

@Composable
private fun KindStep(form: SearchForm, others: List<SavedSearch>, onChange: (SearchForm) -> Unit) {
  Hint("Choose one or more. Agents look for everything of that kind, whatever the job is called. What fits your profile, they read in the Profile tab.")
  Pick(
    form.search.kinds, { onChange(form.copy(search = form.search.copy(kinds = it), kind = "")) }, any = "Any kind of work",
    ideas = KIND_IDEAS + others.flatMap { it.kinds }, typed = form.kind, onType = { onChange(form.copy(kind = it)) }, label = "Something else",
  )
}

@Composable
private fun WhereStep(form: SearchForm, others: List<SavedSearch>, onChange: (SearchForm) -> Unit) {
  ChipChoice(null, WORKPLACES, form.search.workplace) { onChange(form.copy(search = form.search.copy(workplace = it))) }
  Text("In which countries?", style = MaterialTheme.typography.titleMedium)
  Pick(
    form.search.countries, { onChange(form.copy(search = form.search.copy(countries = it), country = "")) }, any = "Anywhere in the world",
    ideas = COUNTRY_IDEAS + others.flatMap { it.countries }, typed = form.country, onType = { onChange(form.copy(country = it)) }, label = "Another country", complete = COUNTRIES,
  )
}

@Composable
private fun MustStep(form: SearchForm, hints: List<PayHint>, onChange: (SearchForm) -> Unit) {
  Hint("Leave out what doesn't matter to you.")
  PaddedCard {
    Text("Pay", style = MaterialTheme.typography.titleMedium)
    Line(form.amount, { onChange(form.copy(amount = it)) }, "At least", keyboard = KeyboardType.Decimal)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      MenuField(CURRENCIES, form.currency, { onChange(form.copy(currency = it)) }, { it }, Modifier.weight(1f))
      MenuField(PERIODS, PERIODS.first { it.first == form.per }, { onChange(form.copy(per = it.first)) }, { it.second }, Modifier.weight(1f))
    }
    hints.filter { h -> form.search.countries.any { it.equals(h.country, ignoreCase = true) } }.forEach { h ->
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ChoiceChip("${h.country}: ${payText(h.pay)}", form.with(h.pay) == form, { onChange(form.with(h.pay)) })
        Hint("${h.about}.")
      }
    }
  }
  PaddedCard {
    Text("Languages you can work in", style = MaterialTheme.typography.titleMedium)
    val mine = rememberProfile()?.basics?.languages.orEmpty().map { it.language }
    Pick(
      form.search.languages, { onChange(form.copy(search = form.search.copy(languages = it), language = "")) }, any = "Any language",
      ideas = mine + LANGUAGE_IDEAS, typed = form.language, onType = { onChange(form.copy(language = it)) }, label = "Another language",
    )
  }
  PaddedCard { SwitchRow("The employer has to sponsor a visa", form.search.sponsor, { onChange(form.copy(search = form.search.copy(sponsor = it))) }) }
}

@Composable
private fun CheckStep(form: SearchForm, onChange: (SearchForm) -> Unit, onOpen: (SearchStep) -> Unit) {
  val s = form.search
  Text(searchSentence(s), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
  Line(s.title, { onChange(form.copy(search = s.copy(title = it))) }, "Title (optional)", hint = "What it is called in your list")
  Part(SearchStep.KIND, listOf(s.kinds.joinToString(", ").ifEmpty { "Any kind of work" }), onOpen)
  Part(SearchStep.WHERE, listOf(WORKPLACES.first { it.first == s.workplace }.second, whereText(s.countries).replaceFirstChar(Char::uppercase)), onOpen)
  Part(SearchStep.MUST, mustHaves(s).ifEmpty { listOf("Nothing special") }, onOpen)
  Line(s.note, { onChange(form.copy(search = s.copy(note = it))) }, "Anything else? (optional)", hint = "In your own words, like “small companies” or “part time is fine”")
}

/** What one question was answered with; a tap opens it again. */
@Composable
private fun Part(step: SearchStep, says: List<String>, onOpen: (SearchStep) -> Unit) = PaddedCard(onClick = { onOpen(step) }) {
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(step.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      says.forEach { Text(it) }
    }
    Icon(Icons.Outlined.Edit, "Change", tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/**
 * Chips to choose from, [any] standing for none of them, and a field for what isn't offered. While something is typed the
 * chips are what matches it, of [ideas] and [complete]: above the field, where the keyboard can't cover them.
 */
@Composable
private fun Pick(
  chosen: List<String>, onChange: (List<String>) -> Unit, any: String, ideas: List<String>,
  typed: String, onType: (String) -> Unit, label: String, complete: List<String> = emptyList(),
) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  val focus = LocalFocusManager.current
  val chips = offered(typed, ideas + chosen, complete)
  fun isOn(idea: String) = chosen.any { it.equals(idea, ignoreCase = true) }
  fun add(idea: String) {
    focus.clearFocus()
    onChange(chosen.plusTyped(idea))
  }
  ChipRow {
    if (typed.isBlank()) ChoiceChip(any, chosen.isEmpty(), { onChange(emptyList()) })
    chips.forEach { idea ->
      ChoiceChip(idea, isOn(idea), { if (isOn(idea)) onChange(chosen.filterNot { it.equals(idea, ignoreCase = true) }) else add(idea) }, many = true)
    }
  }
  // Of what is known in full, only what isn't found is worth adding as it was typed.
  if (typed.isNotBlank() && chips.none { it.equals(typed.trim(), ignoreCase = true) } && (complete.isEmpty() || chips.isEmpty())) SecondaryButton({ add(typed) }, icon = Icons.Outlined.Add) { Text("Add “${typed.trim()}”") }
  CocoTextField(
    typed, { onType(it.replace('\n', ' ')) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { if (typed.isBlank()) focus.clearFocus() else add(chips.firstOrNull().takeIf { complete.isNotEmpty() } ?: typed) }),
  )
}
