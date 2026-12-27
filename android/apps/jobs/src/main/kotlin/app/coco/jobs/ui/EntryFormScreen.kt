package app.coco.jobs.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import app.coco.core.calendar.Cal
import app.coco.core.calendar.CalDate
import app.coco.core.calendar.Calendar
import app.coco.core.ui.CalendarDateField
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PickedDate
import app.coco.core.ui.SwitchRow
import app.coco.jobs.data.newId
import app.coco.jobs.data.EDUCATION
import app.coco.jobs.data.EntryChange
import app.coco.jobs.data.EntryData
import app.coco.jobs.data.JOB
import app.coco.jobs.data.NewEntry
import app.coco.jobs.data.PROJECT
import app.coco.jobs.data.VOLUNTEER

/** The fields of an entry: [entryId]'s, or a new one's of [type] ([onAdded] gets its id). */
@Composable
fun EntryFormScreen(type: String, entryId: String?, onBack: () -> Unit, onAdded: (String) -> Unit) =
  FormScaffold(entryType(type).one.let { if (entryId == null) "New: $it" else "Change: $it" }, onBack) {
    val repo = LocalServer.current.profile
    val existing = entryId?.let { rememberEntry(it) ?: return@FormScaffold Hint("Loading…") }
    val id = rememberSaveable { entryId ?: newId() }
    var data by rememberDraft(EntryData.serializer()) { existing?.data ?: EntryData() }
    var onCv by rememberSaveable { mutableStateOf(existing?.onCv ?: true) }
    var hours by rememberSaveable { mutableStateOf(existing?.data?.weeklyHours?.let(::number).orEmpty()) }
    var tags by rememberSaveable { mutableStateOf(existing?.data?.tags.orEmpty().joinToString(", ")) }

    PaddedCard {
      when (type) {
        JOB, VOLUNTEER -> WorkFields(data, hours, { hours = it }) { data = it }
        PROJECT -> ProjectFields(data, tags, { tags = it; data = data.copy(tags = it.split(',')) }) { data = it }
        EDUCATION -> EducationFields(data) { data = it }
        else -> WritingFields(data) { data = it }
      }
    }
    PaddedCard { OnCvSwitch(onCv) { onCv = it } }

    FormEnd(
      "${entryType(type).one} saved",
      onDone = { if (entryId == null) onAdded(id) else onBack() },
    ) { problem ->
      val (clean, wrong) = checked(type, data, hours)
      when {
        clean == null -> { problem(wrong!!); null }
        existing == null -> repo.addEntry(NewEntry(id, type, onCv, clean))
        else -> repo.saveEntry(id, EntryChange(onCv, clean))
      }
    }
  }

/** What a link of a project leads to. */
private val LINK_KINDS = listOf("source" to "The code", "live" to "The running thing", "other" to "Something else")

/** How words of a text are marked for the website. */

/** The fields of [type] ready to be sent, or null and what is wrong with them. */
fun checked(type: String, d: EntryData, hours: String): Pair<EntryData?, String?> {
  fun String?.clean() = this?.trim()?.ifEmpty { null }
  val weeklyHours = hours.trim().replace(',', '.').ifEmpty { null }?.let { it.toDoubleOrNull()?.takeIf { n -> n > 0 && n <= 168 } ?: return null to "Hours a week must be a number" }
  fun List<String>?.clean() = this?.mapNotNull { it.clean() }?.distinct()?.ifEmpty { null }
  val logo = d.logo.clean()?.let { typed -> webAddress(typed)?.takeIf { it.startsWith("https://") } ?: return null to "The address of the logo must begin with https://" }
  return when (type) {
    JOB, VOLUNTEER -> {
      if (d.organization.clean() == null) return null to "Enter the organization"
      if (d.end == "") return null to "Pick the month it ended"
      if (d.start != null && d.end != null && d.end < d.start) return null to "It ends before it starts"
      EntryData(organization = d.organization.clean(), about = d.about.clean(), title = d.title.clean(), start = d.start, end = d.end, weeklyHours = weeklyHours, location = d.location.clean(), reference = d.reference.clean(), summary = d.summary.clean(), logo = logo)
    }
    PROJECT -> {
      if (d.title.clean() == null) return null to "Enter the title"
      val links = cleanLinks(d.links.orEmpty()) ?: return null to "One of the links isn't a web address"
      EntryData(title = d.title.clean(), status = d.status, links = links, users = d.users.clean(), summary = d.summary.clean(), note = d.note.clean(), tags = d.tags.clean(), logo = logo)
    }
    EDUCATION -> {
      if (d.degree.clean() == null) return null to "Enter the degree or course"
      // With only a year on one side, only the years can be compared.
      if (d.start != null && d.end != null && minOf(d.start.length, d.end.length).let { d.end.take(it) < d.start.take(it) }) return null to "It ends before it starts"
      EntryData(degree = d.degree.clean(), field = d.field.clean(), school = d.school.clean(), location = d.location.clean(), start = d.start, end = d.end, certificate = d.certificate, notes = d.notes.clean(), coursework = d.coursework.clean(), logo = logo)
    }
    else -> {
      if (d.title.clean() == null) return null to "Enter the title"
      val link = d.link.clean()?.let { webAddress(it) ?: return null to "The link isn't a web address" }
      EntryData(title = d.title.clean(), link = link, date = d.date, logo = logo)
    }
  } to null
}

@Composable
private fun Summary(d: EntryData, onChange: (EntryData) -> Unit) =
  MarkedField(d.summary.orEmpty(), { onChange(d.copy(summary = it)) }, "A few sentences about it", hint = "Above the lines, on CVs and your website.", minLines = 3)

@Composable
private fun Logo(d: EntryData, onChange: (EntryData) -> Unit) =
  Line(d.logo.orEmpty(), { onChange(d.copy(logo = it)) }, "Logo for your website", keyboard = KeyboardType.Uri, hint = "The address of a picture that anyone can open")

@Composable
private fun WorkFields(d: EntryData, hours: String, onHours: (String) -> Unit, onChange: (EntryData) -> Unit) {
  Line(d.organization.orEmpty(), { onChange(d.copy(organization = it)) }, "Organization")
  Line(d.title.orEmpty(), { onChange(d.copy(title = it)) }, "Your title there")
  Line(d.about.orEmpty(), { onChange(d.copy(about = it)) }, "What the organization is", hint = "A few words, like LED display maker")
  // An empty end is one that isn't picked yet: that is not "until now" (null).
  val ended = d.end != null
  MonthField("Start", d.start) { onChange(d.copy(start = it)) }
  SwitchRow("You are still there", !ended, { still -> onChange(d.copy(end = if (still) null else "")) }, note = if (ended) null else "It is shown as “now”.")
  if (ended) MonthField("End", d.end.ifEmpty { null }) { onChange(d.copy(end = it.orEmpty())) }
  Line(hours, onHours, "Hours a week", keyboard = KeyboardType.Decimal)
  Line(d.location.orEmpty(), { onChange(d.copy(location = it)) }, "Place")
  Summary(d, onChange)
  Logo(d, onChange)
  Line(d.reference.orEmpty(), { onChange(d.copy(reference = it)) }, "Who can be asked about it", hint = "A name and how to reach them. It is never on a CV, and an assistant never sees it")
}

@Composable
private fun ProjectFields(d: EntryData, tags: String, onTags: (String) -> Unit, onChange: (EntryData) -> Unit) {
  Line(d.title.orEmpty(), { onChange(d.copy(title = it)) }, "Title")
  ChipChoice("How far it is", PROJECT_STATUSES, d.status) { onChange(d.copy(status = it)) }
  Line(d.users.orEmpty(), { onChange(d.copy(users = it)) }, "Who uses it", hint = "Like 40 people every week")
  Summary(d, onChange)
  Line(d.note.orEmpty(), { onChange(d.copy(note = it)) }, "A short note", hint = "Beside the title, like ~16 stars")
  Line(tags, onTags, "Technologies", hint = "Separated by commas, in the order they are shown")
  LinksEditor(d.links.orEmpty(), LINK_KINDS) { onChange(d.copy(links = it)) }
  Logo(d, onChange)
}

@Composable
private fun EducationFields(d: EntryData, onChange: (EntryData) -> Unit) {
  Line(d.degree.orEmpty(), { onChange(d.copy(degree = it)) }, "Degree or course")
  Line(d.field.orEmpty(), { onChange(d.copy(field = it)) }, "Field")
  Line(d.school.orEmpty(), { onChange(d.copy(school = it)) }, "School")
  Line(d.location.orEmpty(), { onChange(d.copy(location = it)) }, "Place")
  MonthField("Start", d.start, yearAlone = true) { onChange(d.copy(start = it)) }
  MonthField("End", d.end, yearAlone = true) { onChange(d.copy(end = it)) }
  ChipChoice("Certificate", CERTIFICATES, d.certificate) { onChange(d.copy(certificate = it)) }
  LongText(d.coursework.orEmpty().joinToString("\n"), { onChange(d.copy(coursework = it.split('\n'))) }, "Coursework", hint = "One on a line", minLines = 3)
  MarkedField(d.notes.orEmpty(), { onChange(d.copy(notes = it)) }, "Notes", hint = "Shown with it, like finished while working full-time", minLines = 2)
  Logo(d, onChange)
}

@Composable
private fun WritingFields(d: EntryData, onChange: (EntryData) -> Unit) {
  Line(d.title.orEmpty(), { onChange(d.copy(title = it)) }, "Title")
  Line(d.link.orEmpty(), { onChange(d.copy(link = it)) }, "Link", keyboard = KeyboardType.Uri)
  CalendarDateField(
    d.date?.let(CalDate::parseIso)?.let { PickedDate(Calendar.Gregorian, it.m, it.d, it.y) },
    { picked -> onChange(d.copy(date = picked.year?.let { Cal.convert(CalDate(it, picked.month, picked.day), picked.calendar, Calendar.Gregorian).iso() })) },
    label = "Published",
    allowNoYear = false,
  )
  Logo(d, onChange)
}
