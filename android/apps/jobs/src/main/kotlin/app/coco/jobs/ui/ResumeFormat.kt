package app.coco.jobs.ui

import app.coco.jobs.data.ChosenSkills
import app.coco.jobs.data.EDUCATION
import app.coco.jobs.data.Entry
import app.coco.jobs.data.JOB
import app.coco.jobs.data.PROJECT
import app.coco.jobs.data.ProfileResponse
import app.coco.jobs.data.Resume
import app.coco.jobs.data.Skill
import app.coco.jobs.data.SkillGroup
import app.coco.jobs.data.VOLUNTEER
import app.coco.jobs.data.newId

/** The parts of a resume, with what they are called; in the order a new one has. */
val SECTIONS = listOf(
  "intro" to "Introduction", "experience" to "Experience", "projects" to "Projects", "volunteering" to "Volunteering",
  "education" to "Education", "writing" to "Writing", "skills" to "Skills", LANGUAGES to "Languages",
)
const val LANGUAGES = "languages"

fun sectionName(id: String): String = SECTIONS.firstOrNull { it.first == id }?.second ?: id

fun sectionOf(entryType: String): String = when (entryType) {
  JOB -> "experience"
  PROJECT -> "projects"
  VOLUNTEER -> "volunteering"
  EDUCATION -> "education"
  else -> "writing"
}

/** The entries on [r], in its order: what is gone or kept off CVs isn't on it. */
fun entriesOn(r: Resume, p: ProfileResponse): List<Entry> = r.entries.mapNotNull { c -> p.entries.firstOrNull { it.id == c.id && it.onCv } }

/** The skills on it, under the names they have there. */
fun skillsOn(picked: List<ChosenSkills>, all: List<SkillGroup>): List<SkillGroup> = picked.mapNotNull { c ->
  val group = all.firstOrNull { it.id == c.id } ?: return@mapNotNull null
  val items = c.items.mapNotNull { id -> group.items.firstOrNull { it.id == id } }
  SkillGroup(group.id, c.name?.ifBlank { null } ?: group.name, items).takeIf { items.isNotEmpty() }
}

/** The parts of [r] that have something in them, in order. As the server decides it (workers/jobs/src/cv/selection.ts). */
fun sectionsOn(r: Resume, p: ProfileResponse): List<String> {
  val filled = buildSet {
    if (p.basics.intros.any { it.id == r.introId }) add("intro")
    entriesOn(r, p).forEach { add(sectionOf(it.type)) }
    if (skillsOn(r.skillGroups, p.basics.skillGroups).isNotEmpty()) add("skills")
  }
  val (top, below) = (filled - r.sections.toSet()).partition { it == "intro" }
  return (top + r.sections + below).filter { it in filled || (it == LANGUAGES && p.basics.languages.isNotEmpty()) }
}

/** The list with [item] just before [above]. */
fun <T> List<T>.raised(item: T, above: T): List<T> = (this - item).let { rest -> rest.take(rest.indexOf(above)) + item + rest.drop(rest.indexOf(above)) }

/** [r] with a part of it, one of [shown], a place further up. */
fun raisedSection(r: Resume, shown: List<String>, section: String): Resume =
  r.copy(sections = (r.sections + shown).distinct().raised(section, shown[shown.indexOf(section) - 1]))

/** Where it is used, and what it calls the owner. */
fun resumeLines(r: Resume): List<String> = listOfNotNull(r.headline.ifBlank { null }, pageText(r))

fun pageText(r: Resume): String? = if (r.general) "The main page of your website" else r.path.ifBlank { null }?.let { "$it on your website" }

fun countOf(n: Int, one: String): String = if (n == 1) "1 $one" else "$n ${one}s"

private const val ICON = " | "

/** A group of skills as it is typed: "Next.js | nextdotjs", a skill on each line. */
fun skillLines(skills: List<Skill>): String = skills.joinToString("\n") { listOfNotNull(it.name, it.icon).joinToString(ICON) }

/**
 * The typed lines as skills. One that kept its name keeps its id. When as many lines are new as skills are gone, they were
 * renamed: they keep the ids too, so that resumes still have them. The website does the same (workers/jobs/src/web/profile.tsx).
 */
fun skillsIn(typed: String, before: List<Skill>): List<Skill> {
  val lines = typed.lines().map { l -> l.split('|').map(String::trim) }.filter { it[0].isNotEmpty() }
  val gone = before.toMutableList()
  val kept = lines.map { (name) -> gone.firstOrNull { it.name.equals(name, ignoreCase = true) }?.also(gone::remove)?.id }
  val renamed = if (kept.count { it == null } == gone.size) gone.map { it.id }.toMutableList() else mutableListOf()
  return lines.mapIndexed { i, l -> Skill(kept[i] ?: renamed.removeFirstOrNull() ?: newId(), l[0], l.getOrNull(1)?.lowercase()?.ifEmpty { null }) }
}
