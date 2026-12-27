package app.coco.jobs.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.ChipRow
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.Inset
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.RemovableChip
import app.coco.core.ui.SearchSuggestField
import app.coco.jobs.data.BY_AI
import app.coco.jobs.data.Bullet
import app.coco.jobs.data.BulletChange
import app.coco.jobs.data.NewBullet
import app.coco.jobs.data.newId
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/** One piece of material: [materialId], or a new one. [entryId] says where it is (or goes); null: in general. */
@Composable
fun MaterialScreen(entryId: String?, materialId: String?, onBack: () -> Unit) = FormScaffold(if (materialId == null) "New material" else "Material", onBack) {
  val repo = LocalServer.current.profile
  val profile = rememberProfile() ?: return@FormScaffold Hint("Loading…")
  val existing = materialId?.let { id ->
    val known = if (entryId == null) profile.general else rememberEntry(entryId)?.material ?: return@FormScaffold Hint("Loading…")
    rememberOpened(known.firstOrNull { it.id == id }) ?: return@FormScaffold Hint("It isn't here any more.")
  }
  val id = rememberSaveable { materialId ?: newId() }
  var text by rememberSaveable { mutableStateOf(existing?.text.orEmpty()) }
  var about by rememberSaveable { mutableStateOf(entryId) }

  if (existing != null) {
    PaddedCard {
      Text(materialAuthor(existing), style = MaterialTheme.typography.titleMedium)
      Hint(momentText(existing.createdAt, use24Hour()))
      existing.source?.repository?.let { Hint("Repository: $it") }
      existing.source?.commit?.let { Hint("Commit: $it") }
      existing.source?.link?.let { OpenLink(it) }
    }
  } else Hint("Anything true about it: what you did, how, for whom, with what result. It doesn't have to be well written; it is what your CV is written from.")
  PaddedCard {
    LongText(text, { text = it }, "What happened")
    BelongsTo(about, entryOptions(profile.entries)) { about = it }
  }
  FormEnd(
    "Material saved",
    deleteLabel = existing?.let { "Delete this material" },
    delete = existing?.let { { repo.deleteMaterial(it) } },
    onDone = onBack,
  ) { problem ->
    when {
      text.isBlank() -> { problem("Write something first"); null }
      existing == null -> repo.addMaterial(id, about, text.trim())
      else -> repo.saveMaterial(existing, about, text.trim())
    }
  }
}

/** A web address, whole however long it is, that opens at a tap. Anything else (an agent may send any text) is only shown. */
@Composable
fun OpenLink(url: String) {
  val browser = LocalUriHandler.current
  if (webAddress(url) != url) return Hint(url)
  Text(
    url, Modifier.clickable(role = Role.Button, onClickLabel = "Open") { runCatching { browser.openUri(url) } }.heightIn(min = 48.dp).wrapContentHeight().padding(vertical = 4.dp),
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
  )
}

/** A sentence for CVs about [entryId]: [bulletId], or a new one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BulletScreen(entryId: String, bulletId: String?, onBack: () -> Unit) = FormScaffold(if (bulletId == null) "New bullet" else "Bullet", onBack) {
  val repo = LocalServer.current.profile
  val entry = rememberEntry(entryId) ?: return@FormScaffold Hint("Loading…")
  val general = rememberProfile()?.general.orEmpty()
  val existing: Bullet? = bulletId?.let { id -> rememberOpened(entry.bullets.firstOrNull { it.id == id }) ?: return@FormScaffold Hint("It isn't here any more.") }
  val everything by repo.entries.collectAsStateWithLifecycle()
  val id = rememberSaveable { bulletId ?: newId() }
  var text by rememberSaveable { mutableStateOf(existing?.text.orEmpty()) }
  var angle by rememberSaveable { mutableStateOf(existing?.angle.orEmpty()) }
  var skills by rememberDraft(ListSerializer(String.serializer())) { existing?.skills.orEmpty() }
  var typed by rememberSaveable { mutableStateOf("") }

  fun addSkill(name: String) {
    val clean = name.trim()
    if (clean.isNotEmpty() && skills.none { it.equals(clean, ignoreCase = true) }) skills = skills + clean
    typed = ""
  }

  if (existing == null) Hint("One line about ${entryTitle(entry)} for a CV, in your own words.")
  else {
    Text(bulletAuthor(existing), style = MaterialTheme.typography.titleMedium)
    if (existing.author == BY_AI) Hint("Only text in your words goes on a CV. Rewrite it and it becomes yours.")
  }
  PaddedCard {
  MarkedField(text, { text = it }, "Bullet")
  existing?.draft?.let { draft -> Inset("The draft you rewrote") { Text(draft) } }

  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    // Skills already used on other bullets are offered, so one skill keeps one spelling.
    val used = everything.values.flatMap { e -> e.bullets.flatMap { it.skills } }.distinctBy { it.lowercase() }.sorted()
    SearchSuggestField(
      value = typed,
      onValueChange = { if (it.endsWith(",")) addSkill(it.dropLast(1)) else typed = it },
      suggestions = if (typed.isBlank()) emptyList() else used.filter { u -> u.contains(typed.trim(), ignoreCase = true) && skills.none { it.equals(u, ignoreCase = true) } }.take(6),
      label = "Add a skill it shows",
      title = { it },
      subtitle = { null },
      onSelect = ::addSkill,
    )
    if (typed.isNotBlank()) TextButton(onClick = { addSkill(typed) }) { Text("Add “${typed.trim()}”") }
    ChipRow { skills.forEach { s -> RemovableChip(s, "Remove $s") { skills = skills - s } } }
  }
  Line(angle, { angle = it }, "Angle", hint = "What it brings out, like leadership or performance")
  }

  val sources = existing?.sources.orEmpty().mapNotNull { s -> (entry.material + general).firstOrNull { it.id == s } }
  if (sources.isNotEmpty()) PaddedCard {
    Text("Taken from", style = MaterialTheme.typography.titleSmall)
    sources.forEach { Hint("${materialAuthor(it)}: ${preview(it.text)}") }
  }

  FormEnd(
    "Bullet saved",
    deleteLabel = existing?.let { "Delete this bullet" },
    delete = existing?.let { { repo.deleteBullet(it) } },
    onDone = onBack,
  ) { problem ->
    // A skill still in the field counts too.
    val all = if (typed.isBlank() || skills.any { it.equals(typed.trim(), ignoreCase = true) }) skills else skills + typed.trim()
    when {
      text.isBlank() -> { problem("Write the bullet"); null }
      existing == null -> repo.addBullet(NewBullet(id, entryId, text.trim(), all, angle.trim()))
      else -> repo.saveBullet(existing, BulletChange(text.trim(), all, angle.trim()))
    }
  }
}
