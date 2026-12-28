package app.coco.jobs.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.network.CocoJson
import app.coco.core.network.pathSegment
import app.coco.core.voice.VoiceClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** What the server answered to a change, and the activity rows it wrote ([activity]: what "Undo" takes back; empty when nothing can be). */
data class Changed<out T>(val value: T, val activity: List<Long>)

/** Undoes the latest first, as each undo needs the fields to be as its change left them. */
val Changed<*>.undoOrder: List<Long> get() = activity.reversed()

/**
 * HTTP client for the jobs Worker (docs/jobs/API.md), as the owner. Every call carries the Coco Auth access token from
 * [auth]; errors are core:network ApiExceptions. [serverUrl] is read per request.
 */
class JobsApi(
  serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = OkHttp.create(),
  /** Something changed that can have days to be reminded of. */
  private val onDays: () -> Unit = {},
) : JobsSource, AutoCloseable {
  private val http = CocoHttp.client(
    baseUrl = { serverUrl().trimEnd('/') + "/api/" },
    engine = engine,
    auth = auth,
    requestTimeoutMs = 30_000,
  )

  suspend fun me(): Me = http.get("me").body()

  /** Voice to text (the shared core:voice client). */
  val voice = VoiceClient(http, "transcribe")

  // ---------------------------------------------------------------- Profile

  suspend fun profile(): ProfileResponse = http.get("profile").body()

  /** Everything of Basics except the languages, which have calls of their own. */
  suspend fun saveBasics(basics: Basics): Changed<Basics> = http.put("profile/basics") {
    setBody(
      BasicsBody(basics.name, basics.email, basics.phone, basics.location, basics.links, basics.visa, basics.earliestStart, basics.intros, basics.skillGroups),
    )
  }.changed()

  /** The photo for CVs, a JPEG. */
  suspend fun savePhoto(jpeg: ByteArray): Changed<SavedPhoto> = http.put("profile/photo") { file("image/jpeg", jpeg) }.changed()

  suspend fun photo(): ByteArray = http.get("profile/photo") { longCall() }.bodyAsBytes()

  suspend fun deletePhoto(): Changed<Unit> = http.delete("profile/photo").done()

  suspend fun addLanguage(language: Language): Changed<Language> =
    http.post("profile/languages") { setBody(NewLanguage(language.id, language.language, language.level)) }.changed()

  suspend fun saveLanguage(language: Language): Changed<Language> = http.put("profile/languages/${language.id}") {
    setBody(buildJsonObject { put("language", language.language); put("level", language.level) })
  }.changed()

  suspend fun deleteLanguage(id: String): Changed<Unit> = http.delete("profile/languages/$id").done()

  suspend fun resumes(): List<Resume> = http.get("resumes").body<ResumesResponse>().resumes

  suspend fun addResume(resume: Resume): Changed<Resume> = http.post("resumes") { setBody(resumeBody(resume, isNew = true)) }.changed()

  suspend fun saveResume(resume: Resume): Changed<Resume> = http.put("resumes/${resume.id}") { setBody(resumeBody(resume, isNew = false)) }.changed()

  suspend fun deleteResume(id: String): Changed<Unit> = http.delete("resumes/$id").done()

  /** The resume as a file, made from the profile as it is now. */
  suspend fun resumePdf(id: String): ByteArray = http.get("resumes/$id/cv.pdf") { longCall() }.bodyAsBytes()

  /** Everything the owner chooses; an introduction that is taken off is sent as null. */
  private fun resumeBody(r: Resume, isNew: Boolean) = buildJsonObject {
    val fields = CocoJson.encodeToJsonElement(Resume.serializer(), r).jsonObject
    fields.forEach { (name, value) -> if (name != "general" && (isNew || name != "id")) put(name, value) }
    put("introId", r.introId)
  }

  suspend fun entry(id: String): Entry = http.get("profile/entries/$id").body()

  suspend fun addEntry(entry: NewEntry): Changed<Entry> = http.post("profile/entries") { setBody(entry) }.changed()

  suspend fun saveEntry(id: String, change: EntryChange): Changed<Entry> = http.put("profile/entries/$id") { setBody(change) }.changed()

  suspend fun deleteEntry(id: String): Changed<Unit> = http.delete("profile/entries/$id").done()

  /** [entryId] null: general material, about the owner. */
  suspend fun addMaterial(id: String, entryId: String?, text: String): Changed<Material> = http.post("profile/material") {
    setBody(buildJsonObject { put("id", id); put("entryId", entryId); put("text", text) })
  }.changed()

  suspend fun saveMaterial(id: String, entryId: String?, text: String): Changed<Material> =
    http.put("profile/material/$id") { setBody(buildJsonObject { put("text", text); put("entryId", entryId) }) }.changed()

  suspend fun deleteMaterial(id: String): Changed<Unit> = http.delete("profile/material/$id").done()

  suspend fun addBullet(bullet: NewBullet): Changed<Bullet> = http.post("profile/bullets") { setBody(bullet) }.changed()

  suspend fun saveBullet(id: String, change: BulletChange): Changed<Bullet> = http.put("profile/bullets/$id") { setBody(change) }.changed()

  suspend fun deleteBullet(id: String): Changed<Unit> = http.delete("profile/bullets/$id").done()

  suspend fun addDocument(id: String, entryId: String, name: String, mime: String, bytes: ByteArray): Changed<Document> =
    http.post("profile/entries/$entryId/documents") {
      parameter("name", name)
      parameter("id", id)
      file(mime, bytes)
    }.changed()

  suspend fun document(id: String): ByteArray = http.get("profile/documents/$id") { longCall() }.bodyAsBytes()

  suspend fun deleteDocument(id: String): Changed<Unit> = http.delete("profile/documents/$id").done()

  // ---------------------------------------------------------------- Jobs

  override suspend fun jobs(filter: String, query: String, cursor: String?): JobsPage = http.get("jobs") {
    parameter("filter", filter)
    if (query.isNotBlank()) parameter("q", query)
    parameter("cursor", cursor)
  }.body()

  override suspend fun addJob(job: NewJob): Changed<SavedJob> = http.post("jobs") { setBody(job) }.changed<SavedJob>().also { onDays() }

  override suspend fun job(id: String): Job = http.get("jobs/$id").body()

  override suspend fun saveJob(id: String, changes: JsonObject): Changed<Job> = http.put("jobs/$id") { setBody(changes) }.changed<Job>().also { onDays() }

  override suspend fun setJobStatus(change: StatusChange): Changed<StatusChanged> = http.post("jobs/status") { setBody(change) }.changed<StatusChanged>().also { onDays() }

  override suspend fun submitted(jobId: String, sent: Sent?): Changed<Unit> = http.post("jobs/$jobId/submitted") {
    // No reminder is said with null: what is left out is the server's to choose.
    setBody(buildJsonObject { if (sent != null) { put("submittedAt", sent.submittedAt); put("followUpAt", sent.followUpAt) } })
  }.done().also { onDays() }

  override suspend fun deleteJobs(ids: Collection<String>): Changed<Unit> = http.post("jobs/delete") { setBody(mapOf("ids" to ids.toList())) }.done().also { onDays() }

  /** A job that was only on the phone, with everything on it. Sent again, it is there once. */
  suspend fun moveJob(job: Job) {
    http.post("jobs/move") {
      setBody(buildJsonObject {
        val fields = CocoJson.encodeToJsonElement(Job.serializer(), job).jsonObject
        for (name in MOVED) fields[name]?.let { put(name, it) }
        put("contacts", JsonArray(job.contacts.map(::personBody)))
        put("notes", JsonArray(job.notes.map { n -> buildJsonObject { put("id", n.id); put("text", n.text); put("createdAt", n.createdAt) } }))
        put("history", JsonArray(job.activity.reversed().map { a -> buildJsonObject { put("at", a.at); put("summary", a.summary) } }))
      })
    }
  }

  suspend fun cvPdf(jobId: String): ByteArray = http.get("jobs/$jobId/cv.pdf") { longCall() }.bodyAsBytes()

  override suspend fun addNote(jobId: String, note: NewNote): Changed<Note> = http.post("jobs/$jobId/notes") { setBody(note) }.changed()

  override suspend fun saveNote(id: String, text: String): Changed<Note> = http.put("notes/$id") { setBody(TextBody(text)) }.changed()

  override suspend fun deleteNote(id: String): Changed<Unit> = http.delete("notes/$id").done()

  override suspend fun addPerson(jobId: String, person: Contact): Changed<Unit> = http.post("jobs/$jobId/people") { setBody(personBody(person)) }.done()

  override suspend fun savePerson(jobId: String, person: Contact): Changed<Unit> = http.put("people/${person.id}") { setBody(JsonObject(personBody(person) - "id")) }.done()

  override suspend fun deletePerson(jobId: String, id: String): Changed<Unit> = http.delete("people/$id").done()

  private fun personBody(c: Contact) = buildJsonObject { put("id", c.id); put("name", c.name); put("role", c.role); put("link", c.link); put("facts", c.facts) }

  // ---------------------------------------------------------------- Today

  /** The jobs with a deadline or a follow-up to come. */
  suspend fun reminders(): List<DueJob> = http.get("reminders").body<DueJobs>().jobs

  override suspend fun today(): Today = http.get("today").body()

  suspend fun rewrite(itemId: String, text: String): Changed<Unit> = http.post("today/$itemId/rewrite") { setBody(TextBody(text)) }.done()

  /** The owner's words for a message, which is still to be sent then. */
  suspend fun writeMessage(itemId: String, text: String): Changed<Unit> = http.post("today/$itemId/write") { setBody(TextBody(text)) }.done()

  /** Gives the entry the answer is kept with now, which the server decides. */
  suspend fun answer(itemId: String, text: String): Changed<Answered> = http.post("today/$itemId/answer") { setBody(TextBody(text)) }.changed()

  /** The actions without words: `accept`, `drop`, `dismiss`, `done`, `later`, `retry`, `decline`. */
  override suspend fun act(itemId: String, action: String): Changed<Unit> = http.post("today/$itemId/$action").done().also { onDays() }

  // ---------------------------------------------------------------- Ask Coco

  suspend fun chat(): Chat = http.get("chat").body()

  /** Answers once Coco has: it looks things up and does what it was told before. */
  suspend fun ask(message: NewMessage): Exchange = http.post("chat") { longCall(); setBody(message) }.body<Exchange>().also { onDays() }

  // ---------------------------------------------------------------- Control

  /** [filter]: `all`, `runs`, `found`, `skipped`, `emails` or `errors`; [before] is the last page's `next`. */
  suspend fun activity(filter: String = "all", jobId: String? = null, runId: String? = null, before: Long? = null): ActivityPage =
    http.get("activity") {
      parameter("filter", filter)
      parameter("job", jobId)
      parameter("run", runId)
      parameter("before", before)
    }.body()

  override suspend fun undo(activityId: Long): Changed<Unit> = http.post("activity/$activityId/undo").done().also { onDays() }

  suspend fun run(id: String): Run = http.get("runs/$id").body()

  suspend fun search(): Search = http.get("search").body()

  /** Only the lists in [changes] change. */
  suspend fun saveSearchLists(changes: JsonObject): Changed<Search> = http.put("search") { setBody(changes) }.changed()

  suspend fun addSearch(search: SavedSearch): Changed<SavedSearch> = http.post("searches") { setBody(search) }.changed()

  suspend fun saveSearch(search: SavedSearch): Changed<SavedSearch> = http.put("searches/${search.id}") {
    // No pay is said with null: what is left out stays as it was.
    setBody(JsonObject(mapOf("pay" to JsonNull) + CocoJson.encodeToJsonElement(SavedSearch.serializer(), search).jsonObject - "id"))
  }.changed()

  suspend fun switchSearch(id: String, on: Boolean): Changed<SavedSearch> = http.put("searches/$id") { setBody(buildJsonObject { put("enabled", on) }) }.changed()

  suspend fun deleteSearch(id: String): Changed<Unit> = http.delete("searches/$id").done()

  suspend fun agents(): List<Agent> = http.get("agents").body<AgentsResponse>().agents

  suspend fun addAgent(agent: AgentChange): CreatedAgent = http.post("agents") { setBody(agent) }.body()

  suspend fun saveAgent(id: String, agent: AgentChange): Agent = http.put("agents/$id") { setBody(agent) }.body()

  /** Takes the agent's key away for good. */
  suspend fun revokeAgent(id: String) {
    http.delete("agents/$id")
  }

  suspend fun settings(): Settings = http.get("settings").body()

  /** Only the fields in [changes] change. */
  suspend fun saveSettings(changes: JsonObject): Changed<Settings> = http.put("settings") { setBody(changes) }.changed()

  suspend fun websiteHook(): WebsiteHook = http.get("website-hook").body()

  suspend fun saveWebsiteHook(url: String): WebsiteHook = http.put("website-hook") { setBody(mapOf("url" to url)) }.body()

  suspend fun sendToWebsite(): WebsiteHook = http.post("website-hook/send").body()

  suspend fun connecting(): Connecting = http.get("connect").body()

  /** What agents read before they start; with [agentId], exactly as that agent sees it. */
  suspend fun guide(agentId: String? = null): String = http.get("guide") { parameter("agent", agentId) }.bodyAsText()

  suspend fun devices(): List<Device> = http.get("devices").body<DevicesResponse>().devices

  /** This phone, signed in: how it is notified and its session. Replaces what the server knew. */
  suspend fun registerDevice(request: DeviceRequest): DeviceResponse = http.post("devices") { setBody(request) }.body()

  suspend fun removeDevice(id: String) {
    http.delete("devices/${pathSegment(id)}")
  }

  suspend fun testPush(): TestPushResult = http.post("test-push").body()

  override fun close() = http.close()

  private companion object {
    /** What a job from the phone is sent with as it is. */
    val MOVED = listOf("id", "title", "company", "location", "salary", "language", "visa", "postedOn", "deadline", "url", "posting", "status", "statusReason", "createdAt", "submittedAt", "followUpAt")
    const val LONG_CALL_MS = 300_000L
    const val ACTIVITY_HEADER = "X-Activity"

    fun HttpRequestBuilder.longCall() = timeout { requestTimeoutMillis = LONG_CALL_MS; socketTimeoutMillis = LONG_CALL_MS }

    /** The file itself as the body, with time to send it on a slow connection. */
    fun HttpRequestBuilder.file(mime: String, bytes: ByteArray) {
      longCall()
      contentType(runCatching { ContentType.parse(mime) }.getOrDefault(ContentType.Application.OctetStream))
      setBody(bytes)
    }

    fun HttpResponse.activity(): List<Long> = headers[ACTIVITY_HEADER].orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }

    suspend inline fun <reified T> HttpResponse.changed(): Changed<T> = Changed(body<T>(), activity())

    fun HttpResponse.done(): Changed<Unit> = Changed(Unit, activity())
  }
}
