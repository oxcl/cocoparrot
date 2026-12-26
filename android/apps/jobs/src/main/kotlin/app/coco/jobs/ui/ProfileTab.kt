package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoScaffold
import app.coco.core.ui.FormDialog
import app.coco.core.ui.IconTile
import app.coco.core.ui.ItemCard
import app.coco.core.ui.LabelPill
import app.coco.core.ui.ListSelection
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SelectionTopBar
import app.coco.core.ui.aboveBar
import app.coco.jobs.EditBasics
import app.coco.jobs.EditEntry
import app.coco.jobs.EditIntro
import app.coco.jobs.EditMaterial
import app.coco.jobs.EditResume
import app.coco.jobs.EditSkills
import app.coco.jobs.OpenEntry
import app.coco.jobs.OpenResume
import app.coco.jobs.data.Change
import app.coco.jobs.data.newId
import app.coco.jobs.data.Entry
import app.coco.jobs.data.EntryCounts
import app.coco.jobs.data.LEVELS
import app.coco.jobs.data.Language
import app.coco.jobs.data.Material
import app.coco.jobs.data.reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Everything CVs are made from and the resumes picked from it: basics, languages, introductions, the entries by type and what is known in general. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileTab(selection: ListSelection, go: (NavKey) -> Unit) {
  val repo = LocalServer.current.profile
  val undo = LocalUndo.current
  val profile by repo.profile.collectAsStateWithLifecycle()
  val resumes by repo.resumes.collectAsStateWithLifecycle()
  val error = rememberLoading(Unit) { repo.refresh() }
  /** The language being edited; an id nothing has yet is a new one. */
  var editing by rememberSaveable { mutableStateOf<String?>(null) }

  CocoScaffold(
    topBar = { if (selection.active) SelectionTopBar(selection) else CocoTopBar("Profile") },
    snackbarHost = { undo.Host() },
  ) { padding ->
    val p = profile ?: return@CocoScaffold Waiting(error, Modifier.padding(padding))
    LazyColumn(
      Modifier.padding(padding).fillMaxSize(),
      contentPadding = aboveBar(PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 12.dp)),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      error?.let { item { Offline(it) } }

      item { SectionHeading("Basics") }
      item {
        val lines = basicsLines(p.basics)
        ItemCard(
          title = p.basics.name.ifBlank { "Your name and how to reach you" },
          onClick = { go(EditBasics) },
          start = { CocoAvatar(p.basics.name) },
          snippet = lines.joinToString("\n").ifEmpty { "Tap to fill in what goes at the top of every CV." },
        )
      }

      item { SectionHeading("Resumes", addLabel = "Add") { go(EditResume()) } }
      items(resumes.orEmpty(), key = { "resume:${it.id}" }) { r ->
        ItemCard(title = r.name, onClick = { go(OpenResume(r.id)) }, start = { IconTile(Icons.Outlined.Description) }, snippet = resumeLines(r).joinToString("\n").ifEmpty { null })
      }

      item { SectionHeading("Languages", addLabel = "Add") { editing = newId() } }
      if (p.basics.languages.isEmpty()) item { Hint("No languages yet.", Modifier.padding(horizontal = 4.dp)) }
      items(p.basics.languages, key = { "language:${it.id}" }) { l -> ItemCard(title = l.language, chip = levelName(l.level), onClick = { editing = l.id }) }

      item { SectionHeading("Introductions", addLabel = "Add") { go(EditIntro()) } }
      if (p.basics.intros.isEmpty()) item { Hint("A few sentences about you for the top of a CV, in your own words. Write one for each kind of job.", Modifier.padding(horizontal = 4.dp)) }
      items(p.basics.intros, key = { "intro:${it.id}" }) { i ->
        ItemCard(title = i.label.ifBlank { "Introduction" }, onClick = { go(EditIntro(i.id)) }, snippet = preview(plainWords(i.text)))
      }

      item { SectionHeading("Skills", addLabel = "Add") { go(EditSkills()) } }
      if (p.basics.skillGroups.isEmpty()) item { Hint("What you can do, in groups like Languages or Databases. Each resume picks from them.", Modifier.padding(horizontal = 4.dp)) }
      items(p.basics.skillGroups, key = { "skills:${it.id}" }) { g ->
        ItemCard(title = g.name, onClick = { go(EditSkills(g.id)) }, snippet = g.items.joinToString(", ") { it.name })
      }

      ENTRY_TYPES.forEach { type ->
        val entries = sorted(p.entries.filter { it.type == type.id })
        item { SectionHeading(type.many, addLabel = "Add") { go(EditEntry(type.id)) } }
        if (entries.isEmpty()) item { Hint("Nothing here yet.", Modifier.padding(horizontal = 4.dp)) }
        items(entries, key = { it.id }) { e -> EntryCard(e, selection) { go(OpenEntry(e.id)) } }
      }

      item { SectionHeading(IN_GENERAL, addLabel = "Write") { go(EditMaterial(entryId = null)) } }
      if (p.general.isEmpty()) item { Hint("Things about you that belong to no single entry. Agents that read your profile see them.", Modifier.padding(horizontal = 4.dp)) }
      items(p.general.sortedByDescending { it.createdAt }, key = { it.id }) { m -> MaterialCard(m, selection) { go(EditMaterial(entryId = null, materialId = m.id)) } }
    }
  }

  // Not before the profile is known: then it is clear whether the language is a new one.
  if (profile != null) editing?.let { id ->
    val existing = profile?.basics?.languages.orEmpty().firstOrNull { it.id == id }
    LanguageDialog(id, existing, onDismiss = { editing = null })
  }
}

@Composable
private fun EntryCard(e: Entry, selection: ListSelection, onOpen: () -> Unit) = ItemCard(
  title = entryTitle(e),
  onClick = { if (selection.active) selection.toggle(e.id) else onOpen() },
  onLongClick = { selection.toggle(e.id) },
  selected = selection.tick(e.id),
  start = { IconTile(entryIcon(e.type)) },
  snippet = (entryFacts(e) + countsText(e.counts ?: EntryCounts())).joinToString("\n").ifEmpty { null },
  body = if (e.onCv) null else ({ LabelPill("Not on CVs") }),
)

/** A piece of material in a list: who added it, when, where it comes from and how it begins. */
@Composable
fun MaterialCard(m: Material, selection: ListSelection, onOpen: () -> Unit) = ItemCard(
  title = materialAuthor(m),
  onClick = { if (selection.active) selection.toggle(m.id) else onOpen() },
  onLongClick = { selection.toggle(m.id) },
  selected = selection.tick(m.id),
  subtitle = (listOf(momentText(m.createdAt, use24Hour())) + sourceLines(m)).joinToString("\n"),
  snippet = preview(m.text),
)

/** Adds the language [id], or changes [existing]. */
@Composable
private fun LanguageDialog(id: String, existing: Language?, onDismiss: () -> Unit) {
  val repo = LocalServer.current.profile
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var name by rememberSaveable { mutableStateOf(existing?.language.orEmpty()) }
  var level by rememberSaveable { mutableStateOf(existing?.level) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun run(done: String, change: suspend () -> Change) {
    busy = true
    error = null
    scope.launch {
      try {
        undo.offer(done, change())
        onDismiss()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = "Not saved: ${reason(e)}"
        busy = false
      }
    }
  }

  FormDialog(
    title = if (existing == null) "Add a language" else "Change ${existing.language}",
    confirm = "Save",
    enabled = !busy,
    onConfirm = {
      val chosen = level
      when {
        name.isBlank() -> error = "Enter the language"
        chosen == null -> error = "Choose a level"
        else -> run("Language saved") { repo.saveLanguage(Language(id, name.trim(), chosen), isNew = existing == null) }
      }
    },
    onDismiss = onDismiss,
  ) {
    Line(name, { name = it }, "Language")
    ChipChoice("Level", LEVELS.map { it to levelName(it) }, level) { level = it }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (existing != null) TextButton(enabled = !busy, onClick = { run("Deleted") { repo.deleteLanguage(id) } }) { Text("Delete ${existing.language}", color = MaterialTheme.colorScheme.error) }
  }
}
