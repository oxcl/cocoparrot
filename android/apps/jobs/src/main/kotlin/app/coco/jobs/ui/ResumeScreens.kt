package app.coco.jobs.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.coco.core.ui.CheckRow
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.FactGroup
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.IconTile
import app.coco.core.ui.ItemCard
import app.coco.core.ui.MenuField
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SectionHeading
import app.coco.core.ui.SwitchRow
import app.coco.jobs.EditResume
import app.coco.jobs.EditResumeEntry
import app.coco.jobs.EditResumeSkills
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.ChosenEntry
import app.coco.jobs.data.ChosenSkills
import app.coco.jobs.data.Documents
import app.coco.jobs.data.Resume
import app.coco.jobs.data.SkillGroup
import app.coco.jobs.data.failure
import app.coco.jobs.data.newId
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer

/** A resume as last seen, also after it is deleted, until its screen has closed. */
@Composable
private fun rememberResume(id: String?): Resume? {
  val resumes by LocalServer.current.profile.resumes.collectAsStateWithLifecycle()
  rememberProfile()
  return rememberOpened(resumes?.firstOrNull { it.id == id })
}

/** What a resume takes from the profile, in its order. */
@Composable
fun ResumeScreen(resumeId: String, go: (NavKey) -> Unit, onBack: () -> Unit) {
  val context = LocalContext.current
  val repo = LocalServer.current.profile
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  val profile = rememberProfile()
  val resume = rememberResume(resumeId)
  val offline = rememberLoading(resumeId) { repo.refresh() }
  var busy by remember { mutableStateOf(false) }

  fun run(failed: String, block: suspend () -> Unit) {
    if (busy) return
    busy = true
    scope.launch {
      failure(block)?.let { undo.tell("$failed: $it", problem = true) }
      busy = false
    }
  }
  fun move(moved: Resume) = run("Not moved") { undo.offer("Moved up", repo.saveResume(moved)) }

  ListScreen(resume?.name ?: "Resume", onBack, offline) {
    if (resume == null || profile == null) return@ListScreen
    val on = entriesOn(resume, profile)
    val sections = sectionsOn(resume, profile)
    val left = ENTRY_TYPES.flatMap { t -> sorted(profile.entries.filter { it.type == t.id && it.onCv && it !in on }) }

    item {
      ItemCard(
        title = resume.headline.ifBlank { "No title yet" },
        onClick = { go(EditResume(resumeId)) },
        snippet = listOfNotNull(
          "Sent where no other fits, and what agents start from when they make a CV for a job.".takeIf { resume.general },
          pageText(resume),
          resume.email.ifBlank { null }?.let { "Shows $it" },
          "Tap to change the title, the introduction and the languages.",
        ).joinToString("\n"),
      )
    }
    if (on.isNotEmpty()) item {
      val name = cvName(profile.basics.name, if (resume.general) "" else resume.name)
      suspend fun file(): Uri = repo.resumeFile(resumeId).let { bytes ->
        // The same content is the same file: an older one stays what it was.
        Documents.file(context, "resume-$resumeId-${bytes.contentHashCode()}", name) { bytes }
      }
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(
          {
            run("Not saved") {
              Documents.download(context, file(), name, PDF)
              undo.tell("Saved in Downloads as $name")
            }
          },
          Modifier.fillMaxWidth(), enabled = !busy, icon = Icons.Outlined.Download,
        ) { Text("Download the PDF") }
        SecondaryButton({ run("The PDF can't be opened") { Documents.view(context, file(), PDF) } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Open the PDF") }
      }
    }

    sections.forEachIndexed { i, section ->
      item {
        Row(verticalAlignment = Alignment.CenterVertically) {
          SectionHeading(sectionName(section), Modifier.weight(1f))
          if (i > 0) Up(sectionName(section), !busy) { move(raisedSection(resume, sections, section)) }
        }
      }
      when (section) {
        "intro" -> item { PaddedCard { MarkedText(profile.basics.intros.first { it.id == resume.introId }.text) } }
        LANGUAGES -> item { PaddedCard { Text(profile.basics.languages.joinToString(", ") { "${it.language} (${levelName(it.level)})" }) } }
        "skills" -> {
          item { FactGroup(skillsOn(resume.skillGroups, profile.basics.skillGroups).map { g -> g.name to g.items.joinToString(", ") { it.name } }) }
          item { SecondaryButton({ go(EditResumeSkills(resumeId)) }, Modifier.fillMaxWidth()) { Text("Choose skills") } }
        }
        else -> on.filter { sectionOf(it.type) == section }.let { inIt ->
          inIt.forEachIndexed { at, e ->
            val chosen = resume.entries.first { it.id == e.id }
            item(key = e.id) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                ItemCard(
                  title = chosen.title ?: entryTitle(e), onClick = { go(EditResumeEntry(resumeId, e.id)) }, modifier = Modifier.weight(1f),
                  subtitle = e.data.organization ?: e.data.school,
                  snippet = chosen.bullets.size.takeIf { it > 0 }?.let { countOf(it, "line") },
                )
                if (at > 0) Up(entryTitle(e), !busy) {
                  val above = resume.entries.first { it.id == inIt[at - 1].id }
                  move(resume.copy(entries = resume.entries.raised(chosen, above)))
                }
              }
            }
          }
        }
      }
    }
    if ("skills" !in sections) item {
      SecondaryButton({ go(EditResumeSkills(resumeId)) }, Modifier.fillMaxWidth()) { Text("Choose skills") }
    }

    if (left.isNotEmpty()) item { SectionHeading("Not on it") }
    left.forEach { e ->
      item(key = e.id) {
        ItemCard(title = entryTitle(e), onClick = { go(EditResumeEntry(resumeId, e.id)) }, start = { IconTile(entryIcon(e.type)) }, subtitle = entryType(e.type).one)
      }
    }
    if (on.isEmpty() && left.isEmpty()) item { Hint("There is nothing in your profile yet that can be on a CV.", Modifier.padding(horizontal = 4.dp)) }
  }
}

@Composable
private fun Up(what: String, enabled: Boolean = true, onClick: () -> Unit) =
  IconButton(onClick, enabled = enabled) { Icon(Icons.Outlined.ArrowUpward, "Move $what up") }

/** Its name, title, introduction and page: [resumeId]'s, or a new one's ([onAdded] gets its id). */
@Composable
fun ResumeFormScreen(resumeId: String?, onBack: () -> Unit, onAdded: (String) -> Unit, onDeleted: () -> Unit) =
  FormScaffold(if (resumeId == null) "New resume" else "Change the resume", onBack) {
    val repo = LocalServer.current.profile
    val basics = rememberProfile()?.basics
    val existing = rememberResume(resumeId)
    if (basics == null || (resumeId != null && existing == null)) return@FormScaffold Hint("Loading…")
    var r by rememberDraft(Resume.serializer()) { existing ?: Resume(newId(), sections = SECTIONS.map { it.first }) }

    PaddedCard {
      Line(r.name, { r = r.copy(name = it) }, "What you call it", hint = "Only you and the agents see this name")
      Line(r.headline, { r = r.copy(headline = it) }, "Title", hint = "Under your name, like Backend Developer")
      val none = "" to "None"
      val intros = listOf(none) + basics.intros.map { it.id to it.label.ifBlank { preview(plainWords(it.text), 60) } }
      MenuField(intros, intros.firstOrNull { it.first == r.introId } ?: none, { r = r.copy(introId = it.first.ifEmpty { null }) }, { it.second }, label = "Introduction")
      if (!r.general) Line(r.path, { r = r.copy(path = it) }, "Page on your website", keyboard = KeyboardType.Uri, hint = "Like /backend. Leave it empty when it isn't on your website")
      SwitchRow("Show my languages", LANGUAGES in r.sections, { on -> r = r.copy(sections = if (on) r.sections + LANGUAGES else r.sections - LANGUAGES) })
    }
    FormEnd(
      "Resume saved",
      deleteLabel = existing?.takeIf { !it.general }?.let { "Delete this resume" },
      delete = { repo.deleteResume(r.id) },
      onDone = { if (resumeId == null) onAdded(r.id) else onBack() },
      onDeleted = onDeleted,
    ) { problem ->
      val clean = r.copy(name = r.name.trim(), headline = r.headline.trim(), path = r.path.trim())
      when {
        clean.name.isEmpty() -> { problem("Enter what you call it"); null }
        existing == null -> repo.addResume(clean)
        // What is on it may have changed since this form was opened.
        else -> repo.saveResume(clean.copy(entries = existing.entries, skillGroups = existing.skillGroups))
      }
    }
  }

/** What a resume shows of one entry. */
@Composable
fun ResumeEntryScreen(resumeId: String, entryId: String, onBack: () -> Unit) = FormScaffold("On this resume", onBack) {
  val repo = LocalServer.current.profile
  val resume = rememberResume(resumeId)
  val entry = rememberEntry(entryId)
  if (resume == null || entry == null) return@FormScaffold Hint("Loading…")
  var on by rememberSaveable { mutableStateOf(true) }
  var chosen by rememberDraft(ChosenEntry.serializer()) { resume.entries.firstOrNull { it.id == entryId } ?: ChosenEntry(entryId) }
  val lines = entry.bullets.filter { it.author == BY_OWNER }
  val picked = chosen.bullets.mapNotNull { id -> lines.firstOrNull { it.id == id } }

  Text(entryTitle(entry), style = MaterialTheme.typography.titleLarge)
  PaddedCard {
    SwitchRow("On this resume", on, { on = it })
    if (on) Line(chosen.title.orEmpty(), { chosen = chosen.copy(title = it) }, "Another title on this resume", hint = "Leave it empty to keep the one of the entry")
  }
  if (on) {
    PaddedCard {
      Text("Lines", style = MaterialTheme.typography.titleMedium)
      if (lines.isEmpty()) Hint("You haven't written lines for it yet. You can do that on the entry, under Bullets.")
      lines.forEach { b ->
        CheckRow(plainWords(b.text), b.id in chosen.bullets, { chosen = chosen.copy(bullets = if (it) chosen.bullets + b.id else chosen.bullets - b.id) })
      }
    }
    if (picked.size > 1) Order("Order of the lines", picked, { plainWords(it.text) }) { list -> chosen = chosen.copy(bullets = list.map { it.id }) }
    val all = entry.data.coursework.orEmpty()
    if (all.isNotEmpty()) PaddedCard {
      Text("Coursework", style = MaterialTheme.typography.titleMedium)
      val shown = chosen.coursework ?: all
      ChipRow {
        all.forEach { c ->
          ChoiceChip(c, c in shown, { chosen = chosen.copy(coursework = all.filter { (it in shown) != (it == c) }.takeIf { it.size < all.size }) }, many = true)
        }
      }
    }
  }
  FormEnd(if (on) "Resume saved" else "Not on it any more", onDone = onBack) {
    val clean = chosen.copy(title = chosen.title?.trim()?.ifEmpty { null }, bullets = picked.map { it.id })
    val before = resume.entries
    repo.saveResume(
      resume.copy(entries = if (!on) before.filter { it.id != entryId } else if (before.any { it.id == entryId }) before.map { if (it.id == entryId) clean else it } else before + clean),
    )
  }
}

/** The skills a resume shows. */
@Composable
fun ResumeSkillsScreen(resumeId: String, onBack: () -> Unit) = FormScaffold("Skills on this resume", onBack) {
  val repo = LocalServer.current.profile
  val resume = rememberResume(resumeId)
  val groups = rememberProfile()?.basics?.skillGroups
  if (resume == null || groups == null) return@FormScaffold Hint("Loading…")
  if (groups.isEmpty()) return@FormScaffold Hint("Your profile has no skills yet. Add them in the Profile tab, under Skills.")
  var picked by rememberDraft(ListSerializer(ChosenSkills.serializer())) { resume.skillGroups.filter { c -> groups.any { it.id == c.id } } }

  groups.forEach { g ->
    val now = picked.firstOrNull { it.id == g.id }
    fun set(changed: ChosenSkills) {
      picked = when {
        changed.items.isEmpty() -> picked.filter { it.id != g.id }
        now == null -> picked + changed
        else -> picked.map { if (it.id == g.id) changed else it }
      }
    }
    PaddedCard {
      Text(g.name, style = MaterialTheme.typography.titleMedium)
      ChipRow {
        g.items.forEach { s ->
          val items = now?.items.orEmpty()
          ChoiceChip(s.name, s.id in items, { set((now ?: ChosenSkills(g.id)).copy(items = g.items.map { it.id }.filter { (it in items) != (it == s.id) })) }, many = true)
        }
      }
      if (now != null) Line(now.name.orEmpty(), { set(now.copy(name = it)) }, "Another name for it on this resume")
    }
  }
  if (picked.size > 1) Order("Order of the groups", picked, { c -> c.name?.ifBlank { null } ?: groups.first { it.id == c.id }.name }) { picked = it }
  FormEnd("Skills saved", onDone = onBack) {
    repo.saveResume(resume.copy(skillGroups = picked.map { it.copy(name = it.name?.trim()?.ifEmpty { null }) }))
  }
}

/** Things under each other that can be moved up. */
@Composable
private fun <T> Order(title: String, list: List<T>, name: (T) -> String, onChange: (List<T>) -> Unit) = PaddedCard {
  Text(title, style = MaterialTheme.typography.titleMedium)
  list.forEachIndexed { i, item ->
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(name(item), Modifier.weight(1f).padding(vertical = 8.dp))
      if (i > 0) Up(name(item)) { onChange(list.raised(item, list[i - 1])) }
    }
  }
}

/** A group of skills in the profile: [groupId], or a new one. */
@Composable
fun SkillsScreen(groupId: String?, onBack: () -> Unit) = FormScaffold(if (groupId == null) "New group of skills" else "Skills", onBack) {
  val repo = LocalServer.current.profile
  val now = rememberProfile()?.basics ?: return@FormScaffold Hint("Loading…")
  val id = rememberSaveable { groupId ?: newId() }
  val existing = now.skillGroups.firstOrNull { it.id == id }
  var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
  var typed by rememberSaveable { mutableStateOf(skillLines(existing?.items.orEmpty())) }
  PaddedCard {
    Line(name, { name = it }, "What the group is called", hint = "Like Languages or Databases")
    LongText(typed, { typed = it }, "Skills", hint = "One on a line. For its picture on your website, add its name at simpleicons.org after a line like this: Next.js | nextdotjs")
  }
  FormEnd(
    "Skills saved",
    deleteLabel = existing?.let { "Delete this group" },
    delete = { repo.saveBasics(now.copy(skillGroups = now.skillGroups.filter { it.id != id })) },
    onDone = onBack,
  ) { problem ->
    val group = SkillGroup(id, name.trim(), skillsIn(typed, existing?.items.orEmpty()))
    when {
      group.name.isEmpty() -> { problem("Enter what the group is called"); null }
      group.items.isEmpty() -> { problem("Write at least one skill"); null }
      else -> repo.saveBasics(now.copy(skillGroups = if (existing == null) now.skillGroups + group else now.skillGroups.map { if (it.id == id) group else it }))
    }
  }
}
