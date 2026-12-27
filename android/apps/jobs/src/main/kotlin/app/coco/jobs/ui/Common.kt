package app.coco.jobs.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.network.CocoJson
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.MenuField
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.aboveBar
import app.coco.jobs.data.Change
import app.coco.jobs.data.Drafts
import app.coco.jobs.data.Entry
import app.coco.jobs.data.Link
import app.coco.jobs.data.NewJobDraft
import app.coco.jobs.data.ProfileResponse
import app.coco.jobs.data.JobsData
import app.coco.jobs.data.PhoneData
import app.coco.jobs.data.ServerData
import app.coco.jobs.data.failure
import app.coco.jobs.data.reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/** The jobs the screens below show: those on the server, or those on this phone alone. */
val LocalData = staticCompositionLocalOf<JobsData> { error("No JobsData provided") }

/** For the screens there are only with a server. */
val LocalServer = staticCompositionLocalOf<ServerData> { error("No ServerData provided") }

/** The jobs on this phone when they are only there, so that a screen leaves out what takes a server; else null. */
@Composable
fun phoneAlone(): PhoneData? = LocalData.current as? PhoneData

/**
 * Whether Coco or an assistant works on the jobs. Without either the app is a job tracker and says nothing of what only assistants
 * do; nothing is lost, and it is all there again once one does. Until the server has said which there are: yes.
 */
@Composable
fun assisted(): Boolean {
  val server = LocalData.current as? ServerData ?: return false
  val agents by server.control.agents.collectAsStateWithLifecycle()
  val today by server.today.state.collectAsStateWithLifecycle()
  return today.shown?.coco != null || agents?.agents?.any { it.revokedAt == null } ?: true
}

/** Whether the server keeps files: documents, the photo, PDFs of CVs. Until it has said so: yes. */
@Composable
fun keepsFiles(): Boolean {
  val control = LocalServer.current.control
  val me by control.me.collectAsStateWithLifecycle()
  LaunchedEffect(control) { failure { control.refreshMe() } }
  return me?.files ?: true
}

const val NO_FILES = "Your server keeps no files. You can turn them on in Settings, under Account and sync."

val LocalDrafts = staticCompositionLocalOf<Drafts> { error("No Drafts provided") }
val LocalNewJob = staticCompositionLocalOf<NewJobDraft> { error("No NewJobDraft provided") }

/** The profile as last seen; loaded when nothing is known yet (a form reopened after the app was killed). */
@Composable
fun rememberProfile(): ProfileResponse? {
  val repo = LocalServer.current.profile
  val profile by repo.profile.collectAsStateWithLifecycle()
  LaunchedEffect(profile == null) { if (profile == null) runCatching { repo.refresh() } }
  return profile
}

/** An entry with everything in it, as last seen; loaded when it isn't known yet. */
@Composable
fun rememberEntry(id: String): Entry? {
  val repo = LocalServer.current.profile
  val entries by repo.entries.collectAsStateWithLifecycle()
  val entry = entries[id]
  LaunchedEffect(id, entry == null) { if (entry == null) runCatching { repo.refreshEntry(id) } }
  return entry
}

/**
 * What a form opened, as it is now, and as it was last once it is gone from there: deleting it or moving it to another
 * entry must not take the form away before it has closed itself and offered "Undo".
 */
@Composable
fun <T : Any> rememberOpened(found: T?): T? {
  val last = remember { arrayOfNulls<Any>(1) }
  if (found != null) last[0] = found
  @Suppress("UNCHECKED_CAST")
  return last[0] as T?
}

/** What a form holds while it is edited: survives turning the phone and the app being killed in the background. */
@Composable
fun <T : Any> rememberDraft(serializer: KSerializer<T>, start: () -> T): MutableState<T> = rememberSaveable(
  stateSaver = Saver(save = { CocoJson.encodeToString(serializer, it) }, restore = { CocoJson.decodeFromString(serializer, it) }),
) { mutableStateOf(start()) }

/** Runs [load] whenever the screen is opened and come back to; answers why the last time failed, or null. */
@Composable
fun rememberLoading(key: Any?, load: suspend () -> Unit): String? {
  val scope = rememberCoroutineScope()
  var error by remember(key) { mutableStateOf<String?>(null) }
  LifecycleResumeEffect(key) {
    val loading = scope.launch { error = failure(load) }
    onPauseOrDispose { loading.cancel() }
  }
  return error
}

/** A screen that is one scrolling list, with a back arrow (none without [onBack]: a tab) and why it couldn't be refreshed. [undo] is where "Undo" is offered. */
@Composable
fun ListScreen(title: String, onBack: (() -> Unit)?, offline: String? = null, bottomBar: @Composable () -> Unit = {}, state: LazyListState = rememberLazyListState(), undo: @Composable () -> Unit = { LocalUndo.current.Host() }, content: LazyListScope.() -> Unit) = CocoScaffold(
  topBar = { CocoTopBar(title, onBack) },
  snackbarHost = undo,
  bottomBar = bottomBar,
) { padding ->
  LazyColumn(
    Modifier.padding(padding).fillMaxSize(),
    state = state,
    contentPadding = aboveBar(PaddingValues(12.dp)),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    offline?.let { item { Offline(it) } }
    content()
  }
}

@Composable
fun Offline(why: String) = Hint("Offline: $why", Modifier.padding(horizontal = 4.dp), error = true)

@Composable
fun use24Hour(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, error: Boolean = false) =
  Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)

/** Shown in place of what isn't loaded yet, or can't be. */
@Composable
fun Waiting(error: String?, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
  Text(error ?: "Loading…", textAlign = TextAlign.Center, color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Whether an entry may be on a CV, with what that means. */
@Composable
fun OnCvSwitch(on: Boolean, onChange: (Boolean) -> Unit) =
  SwitchRow(ON_CV, on, onChange, note = "Switched off, it never goes on a CV you send. An assistant still reads it, for example to fill in a form that asks for your full history.")

/** An entry as it is offered in a menu: its title and, below it, a word about it. */
data class EntryOption(val id: String, val title: String, val about: String)

/** The entries of the profile in the order it shows them. */
fun entryOptions(entries: List<Entry>): List<EntryOption> =
  ENTRY_TYPES.flatMap { t -> sorted(entries.filter { it.type == t.id }).map { EntryOption(it.id, entryTitle(it), t.one) } }

/** What a text belongs to: an entry, or the owner in general (null). */
@Composable
fun BelongsTo(entryId: String?, entries: List<EntryOption>, onSelect: (String?) -> Unit) {
  val general = EntryOption("", IN_GENERAL, "")
  val chosen = if (entryId == null) general else entries.firstOrNull { it.id == entryId } ?: EntryOption(entryId, "An entry", "")
  MenuField(listOf(general) + entries, chosen, { onSelect(it.id.ifEmpty { null }) }, { it.title }, label = "About", about = { it.about.ifEmpty { null } })
}

const val IN_GENERAL = "You in general"

/** One line of a form. */
@Composable
fun Line(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, hint: String? = null) {
  CocoTextField(
    value, onChange, modifier.fillMaxWidth(),
    label = { Text(label) },
    supportingText = hint?.let { { Text(it) } },
    keyboardOptions = KeyboardOptions(
      capitalization = if (keyboard == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
      keyboardType = keyboard,
    ),
  )
}

/** A text of any length. */
@Composable
fun LongText(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, hint: String? = null, minLines: Int = 6) = CocoTextField(
  value, onChange, modifier.fillMaxWidth(),
  enabled = enabled,
  label = { Text(label) },
  supportingText = hint?.let { { Text(it) } },
  minLines = minLines,
  keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
)

/** Web addresses with a name for each, and what it leads to when there are [kinds]. */
@Composable
fun LinksEditor(links: List<Link>, kinds: List<Pair<String, String>> = emptyList(), onChange: (List<Link>) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  Text("Links", style = MaterialTheme.typography.labelLarge)
  links.forEachIndexed { i, link ->
    fun set(changed: Link) = onChange(links.mapIndexed { j, l -> if (j == i) changed else l })
    Line(link.label, { set(link.copy(label = it)) }, "Name, like GitHub")
    Line(link.url, { set(link.copy(url = it)) }, "Web address", keyboard = KeyboardType.Uri)
    if (kinds.isNotEmpty()) ChipChoice("It leads to", kinds, link.kind) { set(link.copy(kind = it)) }
    TextButton(onClick = { onChange(links.filterIndexed { j, _ -> j != i }) }) { Text("Remove this link") }
  }
  SecondaryButton(onClick = { onChange(links + Link()) }, icon = Icons.Outlined.Add) { Text("Add a link") }
}

/** The links as they are sent: without empty rows, every address complete. Null when one isn't a web address. */
fun cleanLinks(links: List<Link>): List<Link>? = links.filter { it.label.isNotBlank() || it.url.isNotBlank() }.map { it.copy(label = it.label.trim(), url = webAddress(it.url) ?: return null) }

/**
 * The end of every form here: what is wrong, Save, and (for what exists already) Delete. [save] returns null when the
 * form isn't complete, having said so with its argument. What was done can be undone on the screen [onDone] leads to.
 */
@Composable
fun FormEnd(
  saved: String,
  deleteLabel: String? = null,
  delete: (suspend () -> Change)? = null,
  onDone: () -> Unit,
  onDeleted: () -> Unit = onDone,
  save: suspend (problem: (String) -> Unit) -> Change?,
) {
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun run(done: String, failed: String, leave: () -> Unit, block: suspend () -> Change?) {
    busy = true
    error = null
    scope.launch {
      try {
        val change = block()
        if (change != null) {
          undo.offer(done, change)
          leave()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = "$failed: ${reason(e)}"
      } finally {
        busy = false
      }
    }
  }

  error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
  PrimaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { run(saved, "Not saved", onDone) { save { error = it } } }) {
    Text(if (busy) "Saving…" else "Save")
  }
  if (deleteLabel != null && delete != null) {
    TextButton(enabled = !busy, onClick = { run("Deleted", "Not deleted", onDeleted, delete) }) { Text(deleteLabel, color = MaterialTheme.colorScheme.error) }
  }
}
