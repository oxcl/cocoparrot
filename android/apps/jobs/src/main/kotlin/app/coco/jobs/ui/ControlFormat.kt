package app.coco.jobs.ui

import app.coco.core.network.CocoJson
import app.coco.jobs.data.Activity
import app.coco.jobs.data.Agent
import app.coco.jobs.data.BY_AI
import app.coco.jobs.data.BY_BASICS
import app.coco.jobs.data.BY_OWNER
import app.coco.jobs.data.Pay
import app.coco.jobs.data.Search
import app.coco.jobs.data.Settings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

// ---------------------------------------------------------------- History

val ACTIVITY_FILTERS = listOf("all" to "All", "runs" to "Runs", "found" to "Found", "skipped" to "Skipped", "emails" to "Emails", "errors" to "Errors")

/** One field of a change. [before] is null for what was added, [after] for what was deleted. */
data class FieldChange(val label: String, val before: String?, val after: String?)

private val FIELD_NAMES = mapOf(
  "statusReason" to "Reason", "submittedAt" to "Submitted", "postedOn" to "Posted", "deadline" to "Apply until", "url" to "Web address", "posting" to "Text of the ad",
  "entryId" to "About", "onCv" to ON_CV, "text" to "Text", "author" to "Whose words", "weeklyHours" to "Hours a week", "about" to "What the organization is",
  "headline" to "Title", "introId" to "Introduction", "skillGroups" to "Skills", "path" to "Page on your website", "sections" to "Order", "entries" to "What is on it",
  "earliestStart" to "Earliest start", "intros" to "Introductions", "users" to "Who uses it", "reference" to "Who can be asked",
  "kinds" to "Kind of work", "pay" to "Pay at least", "sponsor" to "The employer sponsors a visa", "enabled" to "Switched on",
  "websiteUrl" to "Website", "mailDomain" to "Domain of the addresses", "guideText" to "Your words for agents", "location" to "Place",
)

private val MONTH = Regex("\\d{4}-\\d{2}")

/** What a row of the history changed, field by field. [entryName] says what an entry is called, null when it isn't known. */
fun fieldChanges(row: Activity, use24Hour: Boolean, entryName: (String) -> String?): List<FieldChange> {
  val before = row.before.orEmpty()
  val after = row.after.orEmpty()
  // Adding and deleting say so in the summary; what is worth showing is what the thing holds.
  val holds = { fields: Map<String, JsonElement>, other: Map<String, JsonElement>, name: String ->
    fields[name]?.let { fieldText(name, it, use24Hour, entryName) }?.takeUnless { it == EMPTY && name !in other }
  }
  return (before.keys + after.keys).filter { it != "deleted" }.map { name ->
    val label = FIELD_NAMES[name] ?: SEARCH_LISTS.firstOrNull { it.id == name }?.label ?: name.replace(Regex("([A-Z])")) { " " + it.value.lowercase() }.replaceFirstChar(Char::uppercase)
    // History keeps only which text it was, not the text.
    if (name == "posting") FieldChange(label, "The text before".takeIf { name in before }, "Another text".takeIf { name in after })
    else FieldChange(label, holds(before, after, name), holds(after, before, name))
  }.filter { it.before != null || it.after != null }
}

private const val EMPTY = "Empty"

/** The value of the field [name] in words. */
fun fieldText(name: String, value: JsonElement, use24Hour: Boolean, entryName: (String) -> String?): String = when (value) {
  is JsonNull -> when (name) {
    "end" -> "Now"
    "entryId" -> IN_GENERAL
    else -> EMPTY
  }
  is JsonPrimitive -> {
    val text = value.contentOrNull.orEmpty()
    when {
      text.isBlank() -> EMPTY
      !value.isString && value.booleanOrNull != null -> if (value.boolean) "Yes" else "No"
      name == "introId" -> "Another introduction"
      name == "workplace" -> WORKPLACES.firstOrNull { it.first == text }?.second ?: text
      name == "submittedAt" -> value.longOrNull?.let { momentText(it, use24Hour) } ?: text
      name == "status" -> PROJECT_STATUSES.firstOrNull { it.first == text }?.second ?: jobStatus(text).label
      name == "author" -> when (text) { BY_OWNER -> "Yours"; BY_AI -> "Drafted by AI"; BY_BASICS -> "From Basics"; else -> text }
      name == "level" -> levelName(text)
      name == "certificate" -> CERTIFICATES.firstOrNull { it.first == text }?.second ?: text
      name == "entryId" -> entryName(text) ?: "An entry"
      name in setOf("postedOn", "deadline", "date") -> bothDates(text)
      MONTH.matches(text) -> monthText(text)
      else -> text
    }
  }
  is JsonArray -> value.joinToString("\n") {
    when (name) {
      "rights" -> rightName((it as? JsonPrimitive)?.contentOrNull.orEmpty())
      "sections" -> sectionName((it as? JsonPrimitive)?.contentOrNull.orEmpty())
      "entries" -> chosenText(it as JsonObject, entryName)
      "skillGroups" -> skillsText(it as JsonObject)
      else -> fieldText("", it, use24Hour, entryName)
    }
  }.ifEmpty { EMPTY }
  // A link or an introduction: its texts, without the id.
  is JsonObject -> if (name == "pay") payText(CocoJson.decodeFromJsonElement(Pay.serializer(), value)) else value.filterKeys { it != "id" }.values.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.ifBlank { null } }.joinToString("\n").ifEmpty { EMPTY }
}

private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.list(name: String): List<JsonElement> = (this[name] as? JsonArray).orEmpty()

private fun chosenText(entry: JsonObject, entryName: (String) -> String?) =
  "${entry.text("title") ?: entryName(entry.text("id").orEmpty()) ?: "An entry"}: ${countOf(entry.list("bullets").size, "bullet")}"

/** The profile names its skills, a resume only says which. */
private fun skillsText(group: JsonObject): String {
  val items = group.list("items")
  val names = items.mapNotNull { (it as? JsonObject)?.text("name") }
  return listOfNotNull(group.text("name"), names.joinToString(", ").ifEmpty { countOf(items.size, "skill") }).joinToString(": ")
}

// ---------------------------------------------------------------- Search and settings

/** A text or a list the owner writes for the agents: a field of the search or of the settings, on a page of its own. */
data class OwnerField(val id: String, val label: String, val hint: String)

/** What holds for every search. */
val SEARCH_LISTS = listOf(
  OwnerField("companies", "Companies to watch", "Their own career pages are looked at too."),
  OwnerField("sources", "Where to look", "Job boards, newsletters and other places the agents shouldn't miss."),
  OwnerField("avoid", "Avoid", "Companies, industries or anything else you never want, whatever the search."),
)

const val WEBSITE = "websiteUrl"
const val MAIL_DOMAIN = "mailDomain"
const val GUIDE_TEXT = "guideText"

val SETTING_FIELDS = listOf(
  OwnerField(WEBSITE, "Website", "Your homepage. CVs link to it."),
  OwnerField(
    MAIL_DOMAIN, "An address per application",
    "Enter the domain, like example.com. Each application, and each resume but the general one, then shows an address of its own, like jh-desk@example.com. " +
      "Your mail has to accept every address there that begins with jh-. Empty: they all show the email in your basics.",
  ),
  OwnerField(GUIDE_TEXT, "Your words for agents", "What holds for every application, like which resumes get your photo. Every agent reads it, and Coco adds what you tell it on a job."),
)

fun Search.list(field: String): List<String> = when (field) {
  "sources" -> sources
  "companies" -> companies
  else -> avoid
}

fun Settings.text(field: String): String = when (field) {
  WEBSITE -> websiteUrl
  MAIL_DOMAIN -> mailDomain
  else -> guideText
}

// ---------------------------------------------------------------- Agents

/** What an agent may be allowed to do, with what it means. */
data class Right(val id: String, val label: String, val meaning: String)

const val MANAGE = "manage"

/** What [MANAGE] brings along. */
val MANAGE_INCLUDES = setOf("jobs", "material")

val RIGHTS = listOf(
  Right("jobs", "Add jobs", "Saves the jobs it finds."),
  Right("judge", "Judge jobs", "Says which jobs fit you and which come first, looking at all your jobs and what came of them. The ones it would skip are skipped, the ones it would apply for are prepared."),
  Right("research", "Research companies", "Finds out about a company and who to write to there."),
  Right("write", "Prepare applications", "Chooses what goes on a CV and drafts what is missing. You write the final text."),
  Right("material", "Add material", "Adds what it finds out about your work, for example from a repository."),
  Right("mail", "Mail", "Email isn't part of Coco Jobs yet, so this allows nothing for now."),
  Right(MANAGE, "Manage", "Changes what you can: jobs, their status, the search, your profile. Never your own words, never “submitted”. Includes adding jobs and material."),
)

fun rightName(id: String): String = RIGHTS.firstOrNull { it.id == id }?.label ?: id

fun agentLines(a: Agent, use24Hour: Boolean): List<String> = listOfNotNull(
  a.revokedAt?.let { "Revoked ${momentText(it, use24Hour)}" },
  a.lastSeenAt?.let { "Last seen ${momentText(it, use24Hour)}" } ?: "Never seen",
  "Made ${momentText(a.createdAt, use24Hour)}",
) + RIGHTS.filter { it.id in a.rights }.map { it.label }
