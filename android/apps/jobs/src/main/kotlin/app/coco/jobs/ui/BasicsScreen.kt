package app.coco.jobs.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.jobs.data.Basics
import app.coco.jobs.data.newId
import app.coco.jobs.data.Intro

/** Name, contact details, links, what forms always ask, and the photo. Languages and introductions are edited on their own. */
@Composable
fun BasicsScreen(onBack: () -> Unit) = FormScaffold("Basics", onBack) {
  val repo = LocalServer.current.profile
  val now = rememberProfile()?.basics ?: return@FormScaffold Hint("Loading…")
  var b by rememberDraft(Basics.serializer()) { now }
  PaddedCard {
  Line(b.name, { b = b.copy(name = it) }, "Name")
  Line(b.email, { b = b.copy(email = it) }, "Email", keyboard = KeyboardType.Email)
  Line(b.phone, { b = b.copy(phone = it) }, "Phone", keyboard = KeyboardType.Phone)
  Line(b.location, { b = b.copy(location = it) }, "Where you live", hint = "As it goes on a CV, like Yerevan, Armenia")
  LinksEditor(b.links) { b = b.copy(links = it) }
  Line(b.visa, { b = b.copy(visa = it) }, "Visa", hint = "For forms only, never on a CV")
  Line(b.earliestStart, { b = b.copy(earliestStart = it) }, "Earliest start", hint = "For forms only, like one month after signing")
  }
  PhotoCard(now.photo)
  FormEnd("Basics saved", onDone = onBack) { problem ->
    val links = cleanLinks(b.links)
    if (links == null) {
      problem("One of the links isn't a web address")
      null
    } else repo.saveBasics(
      // Introductions and skills as they are now: this form doesn't show them.
      b.copy(
        name = b.name.trim(), email = b.email.trim(), phone = b.phone.trim(), location = b.location.trim(), links = links,
        visa = b.visa.trim(), earliestStart = b.earliestStart.trim(), intros = now.intros, skillGroups = now.skillGroups,
      ),
    )
  }
}

/** One introduction, written by the owner: [introId], or a new one. */
@Composable
fun IntroScreen(introId: String?, onBack: () -> Unit) = FormScaffold(if (introId == null) "New introduction" else "Introduction", onBack) {
  val repo = LocalServer.current.profile
  val now = rememberProfile()?.basics ?: return@FormScaffold Hint("Loading…")
  val id = rememberSaveable { introId ?: newId() }
  val existing = now.intros.firstOrNull { it.id == id }
  var label by rememberSaveable { mutableStateOf(existing?.label.orEmpty()) }
  var text by rememberSaveable { mutableStateOf(existing?.text.orEmpty()) }
  Hint("A few sentences for the top of a CV. Agents choose which one fits a job; only you can write or change it.")
  PaddedCard {
    Line(label, { label = it }, "What it is for", hint = "Like Backend jobs. Not on the CV")
    MarkedField(text, { text = it }, "Introduction")
  }
  FormEnd(
    "Introduction saved",
    deleteLabel = existing?.let { "Delete this introduction" },
    delete = { repo.saveBasics(now.copy(intros = now.intros.filter { it.id != id })) },
    onDone = onBack,
  ) { problem ->
    if (text.isBlank()) {
      problem("Write the introduction")
      null
    } else {
      val intro = Intro(id, label.trim(), text.trim())
      repo.saveBasics(now.copy(intros = if (existing == null) now.intros + intro else now.intros.map { if (it.id == id) intro else it }))
    }
  }
}
