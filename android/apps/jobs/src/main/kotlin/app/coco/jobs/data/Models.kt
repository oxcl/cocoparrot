package app.coco.jobs.data

import java.util.UUID
import app.coco.core.auth.AuthUser
import app.coco.core.push.PushRegistration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// The objects of docs/jobs/API.md. Fields the app doesn't know are ignored, missing ones get their empty value.

// ---------------------------------------------------------------- Profile

const val JOB = "job"
const val VOLUNTEER = "volunteer"
const val PROJECT = "project"
const val EDUCATION = "education"
const val WRITING = "writing"


const val BY_OWNER = "owner"
const val BY_AI = "ai"
const val BY_BASICS = "basics"

val LEVELS = listOf("A1", "A2", "B1", "B2", "C1", "C2", "native")

/** [kind], of a project's: `source`, `live` or `other`. */
@Serializable data class Link(val label: String = "", val url: String = "", val kind: String? = null)

/** [icon]: its name at simpleicons.org. */
@Serializable data class Skill(val id: String, val name: String = "", val icon: String? = null)

@Serializable data class SkillGroup(val id: String, val name: String = "", val items: List<Skill> = emptyList())

/** An introduction for the top of a CV, in the owner's own words. */
@Serializable data class Intro(val id: String, val label: String = "", val text: String = "")

@Serializable data class Language(val id: String, val language: String = "", val level: String = "")

@Serializable
data class Basics(
  val name: String = "",
  val email: String = "",
  val phone: String = "",
  val location: String = "",
  val links: List<Link> = emptyList(),
  val visa: String = "",
  val earliestStart: String = "",
  val intros: List<Intro> = emptyList(),
  val skillGroups: List<SkillGroup> = emptyList(),
  /** Names the file of the photo for CVs; "" while there is none. */
  val photo: String = "",
  val languages: List<Language> = emptyList(),
)

@Serializable data class SavedPhoto(val photo: String)

/** What `PUT /profile/basics` takes. */
@Serializable
data class BasicsBody(
  val name: String,
  val email: String,
  val phone: String,
  val location: String,
  val links: List<Link>,
  val visa: String,
  val earliestStart: String,
  val intros: List<Intro>,
  val skillGroups: List<SkillGroup>,
)

/** The fields of every entry type in one; each type uses its own (docs/jobs/API.md, "Entry"). Months are `YYYY-MM`; an education's may be only a year. */
@Serializable
data class EntryData(
  val organization: String? = null,
  /** What the organization is. */
  val about: String? = null,
  val title: String? = null,
  val start: String? = null,
  /** Null with a [start] = until now. */
  val end: String? = null,
  val weeklyHours: Double? = null,
  val location: String? = null,
  /** The person who can be asked about it. */
  val reference: String? = null,
  /** A few sentences for CVs and the website. */
  val summary: String? = null,
  /** `idea`, `in_progress` or `shipped`. */
  val status: String? = null,
  val links: List<Link>? = null,
  val users: String? = null,
  /** Beside the title. */
  val note: String? = null,
  val tags: List<String>? = null,
  val degree: String? = null,
  val field: String? = null,
  val school: String? = null,
  val notes: String? = null,
  val coursework: List<String>? = null,
  /** `none`, `expected` or `received`. */
  val certificate: String? = null,
  val link: String? = null,
  /** `YYYY-MM-DD`. */
  val date: String? = null,
  /** The address of a picture, for the website. */
  val logo: String? = null,
)

/** One entry on a resume: [title] is another one than its own; [coursework] null means all there is. */
@Serializable data class ChosenEntry(val id: String, val title: String? = null, val bullets: List<String> = emptyList(), val coursework: List<String>? = null)

/** The skills ([items]: ids) of a group on a resume, with another [name] for it or its own. */
@Serializable data class ChosenSkills(val id: String, val name: String? = null, val items: List<String> = emptyList())

/** A selection from the profile (docs/jobs/API.md, "Resumes"). */
@Serializable
data class Resume(
  val id: String,
  /** The one that is always there. */
  val general: Boolean = false,
  val name: String = "",
  /** Its page on the website; "" for none. */
  val path: String = "",
  /** The address on it. */
  val email: String = "",
  val headline: String = "",
  val introId: String? = null,
  /** Their order. Languages are only on it when named here. */
  val sections: List<String> = emptyList(),
  val entries: List<ChosenEntry> = emptyList(),
  val skillGroups: List<ChosenSkills> = emptyList(),
)

@Serializable data class ResumesResponse(val resumes: List<Resume> = emptyList())

/** How much an entry holds, in the profile's list. */
@Serializable data class EntryCounts(val material: Int = 0, val bullets: Int = 0, val documents: Int = 0)

/** An entry; in the profile's list with [counts], fetched on its own with [material], [bullets] and [documents]. */
@Serializable
data class Entry(
  val id: String,
  val type: String,
  /** Whether it may be on a CV. */
  val onCv: Boolean = true,
  val data: EntryData = EntryData(),
  val counts: EntryCounts? = null,
  val material: List<Material> = emptyList(),
  val bullets: List<Bullet> = emptyList(),
  val documents: List<Document> = emptyList(),
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
)

/** Where an agent found something. */
@Serializable data class MaterialSource(val repository: String? = null, val commit: String? = null, val link: String? = null)

/** One piece of what is known about an entry, or about the owner in general ([entryId] null). */
@Serializable
data class Material(
  val id: String,
  val entryId: String? = null,
  val text: String = "",
  /** `owner` or the agent's name. */
  val addedBy: String = BY_OWNER,
  val source: MaterialSource? = null,
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
)

@Serializable
data class Bullet(
  val id: String,
  val entryId: String = "",
  val text: String = "",
  val author: String = BY_OWNER,
  /** What an agent had drafted before the owner rewrote it. */
  val draft: String? = null,
  /** Ids of the material it is taken from. */
  val sources: List<String> = emptyList(),
  val skills: List<String> = emptyList(),
  val angle: String = "",
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
)

@Serializable
data class Document(
  val id: String,
  val entryId: String = "",
  val name: String = "",
  val mime: String = "application/octet-stream",
  val size: Long = 0,
  val createdAt: Long = 0,
)

@Serializable
data class ProfileResponse(
  val basics: Basics = Basics(),
  val entries: List<Entry> = emptyList(),
  val general: List<Material> = emptyList(),
)

@Serializable data class NewEntry(val id: String, val type: String, val onCv: Boolean, val data: EntryData)

@Serializable data class EntryChange(val onCv: Boolean? = null, val data: EntryData? = null)

@Serializable data class NewLanguage(val id: String, val language: String, val level: String)

@Serializable data class NewBullet(val id: String, val entryId: String, val text: String, val skills: List<String>, val angle: String)

@Serializable data class BulletChange(val text: String, val skills: List<String>, val angle: String)

// ---------------------------------------------------------------- Jobs

const val FOUND = "found"
const val SKIPPED = "skipped"
const val SHORTLISTED = "shortlisted"
const val PREPARING = "preparing"
const val READY = "ready"
const val SUBMITTED = "submitted"
const val INTERVIEW = "interview"
const val OFFER = "offer"
const val REJECTED = "rejected"
const val CLOSED = "closed"

/** What the server says about a fact nobody could find out. */
const val UNKNOWN = "unknown"

@Serializable
data class JobSummary(
  val id: String,
  val title: String = "",
  val company: String = "",
  val location: String = "",
  val salary: String = "",
  val status: String = "",
  val statusReason: String = "",
  /** `apply`, `skip`, or null while no agent judged it. */
  val verdict: String? = null,
  val verdictLine: String = "",
  /** 1 to 5, 5 first; null while no agent gave it one. */
  val priority: Int? = null,
  val postedOn: String? = null,
  val createdAt: Long = 0,
  /** Added as a bare link or text; an agent fills in the rest. */
  val needsDetails: Boolean = false,
  val url: String? = null,
  /** Only of a job that is on this phone alone: the server's list leaves it out. */
  val deadline: String? = null,
)

@Serializable data class JobsPage(val jobs: List<JobSummary> = emptyList(), val next: String? = null, val counts: Map<String, Int> = emptyMap())

@Serializable data class RunRef(val id: String, val purpose: String = "")

@Serializable
data class Note(
  val id: String,
  val text: String = "",
  val addedBy: String = BY_OWNER,
  /** The owner wrote it and Coco hasn't read it yet. */
  val waiting: Boolean = false,
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
)

@Serializable
data class Research(
  val product: String = "",
  val stack: String = "",
  val news: String = "",
  val funding: String = "",
  val blog: String = "",
  val github: String = "",
  /** Why there are fewer than two contacts; "" when there aren't. */
  val contactsNote: String = "",
  val researchedAt: Long = 0,
)

/** Someone at the company worth writing to. */
@Serializable
data class Contact(
  val id: String = "",
  val name: String = "",
  val role: String = "",
  val link: String = "",
  val facts: String = "",
  /** The owner's experience that fits this person. */
  val matching: String = "",
  /** Kept by the person themselves, who can change it; else found by an assistant. */
  val own: Boolean = true,
)

@Serializable data class PdfInfo(val hash: String = "", val size: Long = 0)

/** An application that goes out as a mail. [to] is "" when nobody found the address. */
@Serializable data class MailTo(val to: String = "", val subject: String = "")

/** Why a resume has no file yet. [soon]: it comes by itself. */
@Serializable data class PdfLater(val soon: Boolean = false, val says: String = "")

@Serializable data class CvEntry(val id: String, val heading: String = "", val bullets: List<Bullet> = emptyList())

@Serializable
data class Cv(
  /** What makes this application's address and page its own, like "jh-desk". */
  val alias: String = "",
  /** The address on it. */
  val email: String = "",
  /** Where it leads on the owner's website; "" for nowhere. */
  val website: String = "",
  val headline: String = "",
  val intro: Intro? = null,
  val entries: List<CvEntry> = emptyList(),
  val skillGroups: List<SkillGroup> = emptyList(),
  /** Whether the owner's photo is on it: `no`, `yes`, or `missing` when it should be and there is none. */
  val photo: String = "no",
  /** The cover letter, or with [mail] the text of the mail; "" for none. */
  val letter: String = "",
  val mail: MailTo? = null,
  val pdf: PdfInfo? = null,
  val pdfLater: PdfLater? = null,
)

/** Something about the owner that forms ask for, like their phone number. */
@Serializable
data class Detail(val name: String, val text: String)

/** A question of the application form that nobody answered. */
@Serializable data class FormQuestion(val question: String, val required: Boolean = false)

/** An answer to a question of the application form. */
@Serializable
data class FormAnswer(
  val id: String = "",
  val question: String = "",
  val text: String = "",
  val author: String = BY_AI,
  val draft: String? = null,
)

@Serializable
data class Job(
  val id: String,
  val title: String = "",
  val company: String = "",
  val location: String = "",
  val salary: String = "",
  val status: String = "",
  val statusReason: String = "",
  val verdict: String? = null,
  val verdictLine: String = "",
  val priority: Int? = null,
  val postedOn: String? = null,
  val createdAt: Long = 0,
  val needsDetails: Boolean = false,
  val url: String? = null,
  val source: String = "",
  val language: String = "",
  val visa: String = "",
  val deadline: String? = null,
  val posting: String = "",
  val reasons: List<String> = emptyList(),
  val foundBy: String = BY_OWNER,
  val run: RunRef? = null,
  val notes: List<Note> = emptyList(),
  val research: Research? = null,
  val contacts: List<Contact> = emptyList(),
  val cv: Cv? = null,
  val answers: List<FormAnswer> = emptyList(),
  val submittedAt: Long? = null,
  val followUpAt: Long? = null,
  val nextStep: String = "",
  val items: List<TodayItem> = emptyList(),
  val activity: List<Activity> = emptyList(),
)

/** A job the owner adds, with what is known of it: a title, a company, its address or the text of the ad is enough. */
@Serializable data class NewJob(
  val id: String,
  val url: String? = null,
  val posting: String? = null,
  val title: String? = null,
  val company: String? = null,
  val location: String? = null,
  val salary: String? = null,
  val deadline: String? = null,
)

@Serializable data class SavedJob(val job: Job, val duplicate: Boolean = false)

@Serializable data class StatusChange(val ids: List<String>, val status: String, val reason: String? = null)

@Serializable data class StatusChanged(val changed: Int = 0)

/** When an application was sent, and when to follow up on it (null: never). */
@Serializable data class Sent(val submittedAt: Long, val followUpAt: Long?)

/** A job with days to be reminded of (`GET /reminders`): a [deadline] while it isn't sent, [followUpAt] while it goes on. */
@Serializable data class DueJob(val id: String, val title: String = "", val company: String = "", val url: String? = null, val deadline: String? = null, val followUpAt: Long? = null)

@Serializable data class DueJobs(val jobs: List<DueJob> = emptyList())

@Serializable data class TextBody(val text: String)

/** [entryId]: the entry the answer is kept with; null: about the owner in general. */
@Serializable data class Answered(val entryId: String? = null)

@Serializable data class NewNote(val id: String, val text: String)

// ---------------------------------------------------------------- Today

@Serializable data class JobRef(val id: String, val title: String = "", val company: String = "", val url: String? = null)

@Serializable data class EntryRef(val id: String, val title: String = "")

/** What an item needs to be done, by its type (docs/jobs/API.md, "Today"). */
@Serializable
data class ItemData(
  /** rewrite: `bullet` or `answer`. */
  val kind: String? = null,
  val draft: String? = null,
  val sources: List<Material> = emptyList(),
  val entry: EntryRef? = null,
  val question: String? = null,
  val reason: String? = null,
  val url: String? = null,
  val details: List<Detail> = emptyList(),
  val pdf: PdfInfo? = null,
  val pdfLater: PdfLater? = null,
  /** submit: the cover letter, or with [mail] the text of the mail; "" for none. */
  val letter: String = "",
  val mail: MailTo? = null,
  val answers: List<FormAnswer> = emptyList(),
  /** submit: what the form asks besides, for the owner to answer there. */
  val left: List<FormQuestion> = emptyList(),
  /** submit: somebody read the form. Otherwise it may ask for more. */
  val formSeen: Boolean = true,
  val deadline: String? = null,
  val contact: Contact? = null,
  /** message: where to write to them, a web or mail address; "" while nobody knows one. */
  val reach: String = "",
  /** message: what the owner wrote; "" until then. */
  val words: String = "",
  /** message: an assistant is about to draft it. */
  val drafting: Boolean = false,
  val submittedAt: Long? = null,
  val contacts: List<Contact> = emptyList(),
  val text: String? = null,
)

@Serializable
data class TodayItem(
  val id: String,
  val type: String,
  val section: String = "todo",
  val job: JobRef? = null,
  val title: String = "",
  val why: String = "",
  val createdAt: Long = 0,
  val data: ItemData = ItemData(),
)

@Serializable
data class Today(
  val top: List<TodayItem> = emptyList(),
  val todo: List<TodayItem> = emptyList(),
  val updates: List<TodayItem> = emptyList(),
  /** What Coco is doing meanwhile; null when it doesn't work here. */
  val coco: CocoAtWork? = null,
)

/** [doing]: what it is at now. [left]: how many things are next. */
@Serializable
data class CocoAtWork(val doing: List<String> = emptyList(), val left: Int = 0, val rests: CocoRests? = null) {
  val busy: Boolean get() = doing.isNotEmpty() || left > 0 && rests == null
}

/** Its AI can't be asked before [until]. [why]: `ai_used_up`, `ai_off` or `ai_unavailable`. */
@Serializable data class CocoRests(val until: Long, val why: String = "")

// ---------------------------------------------------------------- Control

@Serializable
data class Activity(
  val id: Long,
  val at: Long = 0,
  /** `owner`, `system` or the agent's name. */
  val actor: String = "",
  val action: String = "",
  val kind: String = "other",
  val summary: String = "",
  val jobId: String? = null,
  val runId: String? = null,
  val canUndo: Boolean = false,
  val undoneAt: Long? = null,
  val before: JsonObject? = null,
  val after: JsonObject? = null,
)

/** [next] is the `before` of the following page. */
@Serializable data class ActivityPage(val activity: List<Activity> = emptyList(), val next: Long? = null)

/** What the agents look for: the [searches], and the lists that hold for all of them. */
@Serializable
data class Search(
  val searches: List<SavedSearch> = emptyList(),
  val sources: List<String> = emptyList(),
  val companies: List<String> = emptyList(),
  val avoid: List<String> = emptyList(),
  val payHints: List<PayHint> = emptyList(),
)

/** One thing to look for, like IT jobs in Germany. An empty list or null asks for nothing. */
@Serializable
data class SavedSearch(
  val id: String,
  /** The owner's name for it, empty when it has none. */
  val title: String = "",
  val kinds: List<String> = emptyList(),
  val workplace: String = "any",
  val countries: List<String> = emptyList(),
  val pay: Pay? = null,
  val languages: List<String> = emptyList(),
  val sponsor: Boolean = false,
  val note: String = "",
  val enabled: Boolean = true,
)

/** [per]: `year`, `month` or `hour`. */
@Serializable data class Pay(val amount: Double, val currency: String, val per: String)

/** What a visa for [country] asks for. */
@Serializable data class PayHint(val country: String, val pay: Pay, val about: String = "")

@Serializable
data class Agent(
  val id: String,
  val name: String = "",
  val rights: List<String> = emptyList(),
  val createdAt: Long = 0,
  val lastSeenAt: Long? = null,
  val revokedAt: Long? = null,
)

@Serializable data class AgentsResponse(val agents: List<Agent> = emptyList())

@Serializable data class AgentChange(val name: String, val rights: List<String>)

/** A new agent with its [key], which the server tells only once. */
/**
 * [briefing]: one text for the assistant, with the key, the address and everything it needs to begin. [mcp]: how to
 * connect it as an MCP server with this key instead.
 */
@Serializable data class CreatedAgent(val agent: Agent, val key: String, val briefing: String, val mcp: String)

/** How an assistant is connected to the MCP server at [address], one way per assistant. */
@Serializable data class Connecting(val address: String, val ways: List<ConnectWay>)

/** [command]: to be copied into a terminal. */
@Serializable data class ConnectWay(val title: String, val steps: List<String>, val command: String? = null)

@Serializable data class Settings(val websiteUrl: String = "", val mailDomain: String = "", val guideText: String = "", val cocoWorks: Boolean = false)

/** Where the public part of the profile is sent when it changes. [url] is empty when there is none; [problem]: why the last try failed. */
@Serializable data class WebsiteHook(val url: String = "", val secret: String = "", val sentAt: Long? = null, val problem: String = "")

@Serializable data class SkippedJob(val title: String = "", val company: String = "", val url: String? = null, val reason: String = "")

/** One round of an agent; [looked], [found], [skipped] and [problems] are null while it is open. */
@Serializable
data class Run(
  val id: String,
  val agent: String = "",
  val key: String = "",
  val purpose: String = "",
  val openedAt: Long = 0,
  val closedAt: Long? = null,
  val looked: Int? = null,
  val found: Int? = null,
  val skipped: List<SkippedJob>? = null,
  val problems: String? = null,
)

/** [files]: whether the server keeps any: documents, the photo, PDFs of CVs. */
@Serializable data class Me(val user: AuthUser, val agents: Int = 0, val files: Boolean = true, val ai: Boolean = false)

@Serializable data class DeviceRequest(val installationId: String, val name: String, val push: PushRegistration)

/** With the [pushTransports] the server can use. */
@Serializable data class DeviceResponse(val deviceId: String, val pushTransports: List<String> = emptyList())

/** [transport]: `unified`, `socket`, or `none` (it gets no notifications). */
@Serializable data class Device(val id: String, val name: String = "", val lastSeenAt: Long = 0, val transport: String = "none")

@Serializable data class DevicesResponse(val devices: List<Device> = emptyList())

/** How many phones the test went to. */
@Serializable data class TestPushResult(val devices: Int = 0)

/** The id of something new. Made here, so a retry never adds it twice. */
fun newId(): String = UUID.randomUUID().toString()
