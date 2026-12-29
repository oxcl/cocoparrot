package app.coco.jobs.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoJson
import app.coco.jobs.ui.summary
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

class Token : BearerTokenProvider {
  override suspend fun accessToken() = "t1"
  override suspend fun refreshAfterRejected(rejected: String): String? = null
}

/** A jobs server in memory: enough of docs/jobs/API.md to see what the app sends and shows. */
class FakeServer {
  var profile = ProfileResponse()
  val details = LinkedHashMap<String, Entry>()
  var resumes = listOf(Resume("r1", general = true, name = "General", path = "/", sections = listOf("intro", "experience", "skills")))
  val undone = CopyOnWriteArrayList<Long>()

  /** Oldest first; the list is answered newest first. */
  val jobs = LinkedHashMap<String, Job>()

  /** Newest first. */
  var history = emptyList<Activity>()
  val runs = HashMap<String, Run>()
  var search = Search()
  var settings = Settings()
  var agents = emptyList<Agent>()
  var files = true
  var hook = WebsiteHook()

  /** Why the website doesn't take what is sent. */
  var hookProblem = ""
  var pageSize = 50

  /** Today as it is answered; doing an item takes it away. */
  var today = Today()

  /** Where the server finds that an answer belongs. */
  var answerKeptWith: String? = "e1"

  /** What the server says to the next change instead of making it. */
  var refusal: String? = null

  /** "METHOD path" of every request, in order. Tests read it while the app goes on asking. */
  val calls = CopyOnWriteArrayList<String>()

  /** The last body that was sent. */
  var sent = ""
  var offline = false

  /** What Coco answers to a message on a job. */
  var cocoSays: String? = null

  /** The talk with Coco, and what it answers to the next messages. */
  var chat = emptyList<Exchange>()
  var answers: (NewMessage) -> Exchange = { Exchange(it.id, it.text, "All right.", createdAt = 1_766_300_000_000) }

  /** Runs while a change is on its way. */
  var onChange: () -> Unit = {}

  /** The next change is made, but its answer gets lost on the way. */
  var loseNextAnswer = false
  private var activity = 0L

  val api = JobsApi({ "https://j.test" }, Token(), MockEngine { req ->
    if (offline) throw IOException("no route")
    val path = req.url.encodedPath.removePrefix("/api/")
    calls += "${req.method.value} $path"
    val body = req.body.toByteArray().decodeToString()
    if (req.method != HttpMethod.Get) {
      sent = body
      onChange()
      refusal?.let {
        refusal = null
        return@MockEngine respond(JsonObject(mapOf("error" to JsonPrimitive(it))).toString(), HttpStatusCode.Conflict, JSON)
      }
    }
    val query = req.url.parameters
    if (path.startsWith("jobs/j") && path.split('/')[1] !in jobs) return@MockEngine respond("""{"error":"No such job"}""", HttpStatusCode.NotFound, JSON)
    if (req.method != HttpMethod.Get && path.startsWith("today/") && todayItem(path.split('/')[1]) == null) {
      return@MockEngine respond("""{"error":"This is done already"}""", HttpStatusCode.Conflict, JSON)
    }
    val answer = jobsAnswer(req.method, path, query, body) ?: todayAnswer(path, body) ?: controlAnswer(req.method, path, query, body) ?: when {
      req.method == HttpMethod.Get && path == "profile" -> CocoJson.encodeToString(ProfileResponse.serializer(), listed())
      req.method == HttpMethod.Get && path.startsWith("profile/entries/") -> details[path.substringAfterLast('/')]?.let { CocoJson.encodeToString(Entry.serializer(), it) }
        ?: return@MockEngine respond("""{"error":"No such entry"}""", HttpStatusCode.NotFound, JSON)
      path == "profile/material" -> {
        val o = CocoJson.parseToJsonElement(body).jsonObject
        val sent = CocoJson.decodeFromJsonElement(Material.serializer(), o)
        val made = material(sent.id) ?: sent.copy(createdAt = 1_766_000_000_000).also(::put)
        CocoJson.encodeToString(Material.serializer(), made)
      }
      req.method == HttpMethod.Put && path.startsWith("profile/material/") -> {
        val o = CocoJson.parseToJsonElement(body).jsonObject
        val old = material(path.substringAfterLast('/'))!!
        remove(old.id)
        val saved = old.copy(text = o["text"]!!.jsonPrimitive.content, entryId = o["entryId"]!!.jsonPrimitive.let { if (it.isString) it.content else null })
        put(saved)
        CocoJson.encodeToString(Material.serializer(), saved)
      }
      req.method == HttpMethod.Post && path == "profile/entries" -> {
        val e = CocoJson.decodeFromString(NewEntry.serializer(), body)
        details[e.id] = Entry(e.id, e.type, e.onCv, e.data)
        CocoJson.encodeToString(Entry.serializer(), details.getValue(e.id))
      }
      req.method == HttpMethod.Put && path.startsWith("profile/entries/") -> {
        val id = path.substringAfterLast('/')
        val c = CocoJson.decodeFromString(EntryChange.serializer(), body)
        details[id] = details.getValue(id).let { it.copy(onCv = c.onCv ?: it.onCv, data = c.data ?: it.data) }
        CocoJson.encodeToString(Entry.serializer(), details.getValue(id))
      }
      req.method == HttpMethod.Get && path == "resumes" -> CocoJson.encodeToString(ResumesResponse.serializer(), ResumesResponse(resumes))
      req.method == HttpMethod.Get && path.startsWith("resumes/") -> "%PDF"
      path.startsWith("resumes") && req.method != HttpMethod.Delete -> {
        val body = CocoJson.parseToJsonElement(body).jsonObject
        val id = path.substringAfter("resumes/", "").ifEmpty { body["id"]!!.jsonPrimitive.content }
        val saved = CocoJson.decodeFromJsonElement(Resume.serializer(), JsonObject(body + ("id" to JsonPrimitive(id)))).copy(general = resumes.any { it.id == id && it.general })
        resumes = resumes.filter { it.id != id } + saved
        CocoJson.encodeToString(Resume.serializer(), saved)
      }
      req.method == HttpMethod.Put && path == "profile/basics" -> {
        profile = profile.copy(basics = CocoJson.decodeFromString(Basics.serializer(), body).copy(languages = profile.basics.languages, photo = profile.basics.photo))
        CocoJson.encodeToString(Basics.serializer(), profile.basics)
      }
      path == "profile/photo" -> when (req.method) {
        HttpMethod.Get -> profile.basics.photo
        HttpMethod.Put -> {
          profile = profile.copy(basics = profile.basics.copy(photo = body))
          CocoJson.encodeToString(SavedPhoto.serializer(), SavedPhoto(body))
        }
        else -> {
          profile = profile.copy(basics = profile.basics.copy(photo = ""))
          """{"ok":true}"""
        }
      }
      path == "chat" && req.method == HttpMethod.Get -> CocoJson.encodeToString(Chat.serializer(), Chat(chat))
      path == "chat" -> answers(CocoJson.decodeFromString(NewMessage.serializer(), body)).also { chat = chat.filter { x -> x.id != it.id } + it }.let { CocoJson.encodeToString(Exchange.serializer(), it) }
      path.startsWith("activity/") -> {
        chat = chat.map { x -> x.copy(did = x.did.map { if (it.id == path.split('/')[1].toLong()) it.copy(canUndo = false, undoneAt = 1_766_300_100_000) else it }) }
        undone += path.split('/')[1].toLong()
        """{"activity":99}"""
      }
      req.method == HttpMethod.Delete -> {
        val id = path.substringAfterLast('/')
        remove(id)
        details -= id
        resumes = resumes.filter { it.id != id }
        """{"ok":true}"""
      }
      else -> error("Not faked: ${req.method.value} $path")
    }
    if (loseNextAnswer && req.method != HttpMethod.Get) {
      loseNextAnswer = false
      throw IOException("connection reset")
    }
    if (req.method == HttpMethod.Get) respond(answer, headers = JSON)
    else respond(answer, headers = headersOf("Content-Type" to listOf("application/json"), "X-Activity" to listOf("${++activity}")))
  })

  private fun jobsAnswer(method: HttpMethod, path: String, query: Parameters, body: String): String? {
    val id = path.split('/').getOrNull(1)
    return when {
      method == HttpMethod.Get && path == "jobs" -> {
        val found = jobs.values.reversed().filter { j -> query["q"].let { it == null || it.lowercase() in "${j.title} ${j.company}".lowercase() } }
        val tab = found.filter { query["filter"] in filtersOf(it.status, begun = it.cv != null) }
        val from = query["cursor"]?.toInt() ?: 0
        val counts = listOf(FILTER_RUNNING, FILTER_COLLECTED, FILTER_ACTIVE, FILTER_SUBMITTED, FILTER_SKIPPED, FILTER_CLOSED).associateWith { f -> found.count { f in filtersOf(it.status, begun = it.cv != null) } }
        CocoJson.encodeToString(JobsPage.serializer(), JobsPage(tab.drop(from).take(pageSize).map { it.summary() }, (from + pageSize).takeIf { it < tab.size }?.toString(), counts))
      }
      method == HttpMethod.Post && path == "jobs" -> {
        val new = CocoJson.decodeFromString(NewJob.serializer(), body)
        val there = jobs[new.id] ?: jobs.values.firstOrNull { new.url != null && it.url == new.url }
        val job = there ?: Job(new.id, new.title.orEmpty(), new.company.orEmpty(), new.location.orEmpty(), new.salary.orEmpty(), status = FOUND, url = new.url, posting = new.posting.orEmpty(), needsDetails = true, deadline = new.deadline).also { jobs[it.id] = it }
        CocoJson.encodeToString(SavedJob.serializer(), SavedJob(job, duplicate = there != null && there.id != new.id))
      }
      path == "jobs/status" -> {
        val change = CocoJson.decodeFromString(StatusChange.serializer(), body)
        change.ids.forEach { jobs[it] = jobs.getValue(it).copy(status = change.status, statusReason = change.reason.orEmpty()) }
        CocoJson.encodeToString(StatusChanged.serializer(), StatusChanged(change.ids.size))
      }
      method == HttpMethod.Get && path == "jobs/$id/cv.pdf" -> "%PDF"
      path == "jobs/$id/submitted" -> {
        val sent = CocoJson.parseToJsonElement(body).jsonObject
        jobs[id!!] = jobs.getValue(id).copy(status = SUBMITTED, submittedAt = sent["submittedAt"]?.jsonPrimitive?.long ?: 1_766_300_000_000, followUpAt = if ("followUpAt" in sent) sent.getValue("followUpAt").jsonPrimitive.longOrNull else 1_766_904_800_000)
        (today.todo.filter { it.job?.id == id && it.type == "submit" }).forEach { done(it.id) }
        """{"ok":true}"""
      }
      path == "jobs/delete" -> {
        CocoJson.parseToJsonElement(body).jsonObject.getValue("ids").jsonArray.forEach { jobs.remove(it.jsonPrimitive.content) }
        """{"ok":true}"""
      }
      path == "jobs/$id/people" -> {
        val person = CocoJson.decodeFromString(Contact.serializer(), body)
        jobs[id!!] = jobs.getValue(id).run { copy(contacts = contacts.filter { it.id != person.id } + person) }
        body
      }
      path.startsWith("people/") -> {
        val job = jobs.values.first { j -> j.contacts.any { it.id == id && it.own } }
        val person = if (method == HttpMethod.Delete) null else CocoJson.decodeFromJsonElement(Contact.serializer(), JsonObject(CocoJson.parseToJsonElement(body).jsonObject + ("id" to JsonPrimitive(id))))
        jobs[job.id] = job.copy(contacts = job.contacts.mapNotNull { if (it.id == id) person else it })
        """{"ok":true}"""
      }
      path == "reminders" -> CocoJson.encodeToString(DueJobs.serializer(), DueJobs(jobs.values.mapNotNull { it.due() }))
      path == "jobs/$id/notes" -> {
        val new = CocoJson.decodeFromString(NewNote.serializer(), body)
        val job = jobs.getValue(id!!)
        val note = job.notes.firstOrNull { it.id == new.id } ?: Note(new.id, new.text, createdAt = 1_766_300_000_000).also { jobs[id] = job.copy(notes = job.notes + it + listOfNotNull(cocoSays?.let { says -> Note("${it.id}-answer", says, "Coco", createdAt = 1_766_300_001_000) })) }
        CocoJson.encodeToString(Note.serializer(), note)
      }
      path == "notes/$id" -> {
        val job = jobs.values.first { j -> j.notes.any { it.id == id } }
        val note = job.notes.first { it.id == id }
        if (method == HttpMethod.Delete) {
          jobs[job.id] = job.copy(notes = job.notes - note)
          """{"ok":true}"""
        } else {
          val saved = note.copy(text = CocoJson.decodeFromString(TextBody.serializer(), body).text)
          jobs[job.id] = job.copy(notes = job.notes.map { if (it.id == id) saved else it })
          CocoJson.encodeToString(Note.serializer(), saved)
        }
      }
      path == "jobs/$id" -> {
        // The changed fields over the job as it is, as the server answers it.
        if (method == HttpMethod.Put) {
          val whole = CocoJson.encodeToJsonElement(Job.serializer(), jobs.getValue(id!!)).jsonObject
          jobs[id] = CocoJson.decodeFromJsonElement(Job.serializer(), JsonObject(whole + CocoJson.parseToJsonElement(body).jsonObject))
        }
        CocoJson.encodeToString(Job.serializer(), jobs.getValue(id!!))
      }
      else -> null
    }
  }

  private fun todayItem(id: String) = (today.top + today.todo + today.updates).firstOrNull { it.id == id }

  private fun done(id: String) {
    today = today.run { copy(top = top.filter { it.id != id }, todo = todo.filter { it.id != id }, updates = updates.filter { it.id != id }) }
  }

  private fun todayAnswer(path: String, body: String): String? = when {
    path == "today" -> CocoJson.encodeToString(Today.serializer(), today)
    path.startsWith("today/") -> {
      val id = path.split('/')[1]
      // Words for a message leave it there to be sent.
      if (path.endsWith("/write")) today = today.copy(todo = today.todo.map { if (it.id == id) it.copy(data = it.data.copy(words = CocoJson.decodeFromString(TextBody.serializer(), body).text)) else it })
      else done(id)
      if (path.endsWith("/answer")) """{"ok":true,"entryId":${answerKeptWith?.let { "\"$it\"" }}}""" else """{"ok":true}"""
    }
    else -> null
  }

  private fun controlAnswer(method: HttpMethod, path: String, query: Parameters, body: String): String? = when {
    path == "activity" -> {
      val kind = mapOf("runs" to "run", "found" to "found", "skipped" to "skipped", "emails" to "email", "errors" to "error")[query["filter"]]
      val rows = history.filter { (kind == null || it.kind == kind) && (query["run"] == null || it.runId == query["run"]) && it.id < (query["before"]?.toLong() ?: Long.MAX_VALUE) }
      CocoJson.encodeToString(ActivityPage.serializer(), ActivityPage(rows.take(pageSize), rows.take(pageSize).lastOrNull()?.id?.takeIf { rows.size > pageSize }))
    }
    path.startsWith("runs/") -> CocoJson.encodeToString(Run.serializer(), runs.getValue(path.substringAfter('/')))
    path == "search" -> {
      if (method == HttpMethod.Put) {
        val whole = CocoJson.encodeToJsonElement(Search.serializer(), search).jsonObject
        search = CocoJson.decodeFromJsonElement(Search.serializer(), JsonObject(whole + CocoJson.parseToJsonElement(body).jsonObject))
      }
      CocoJson.encodeToString(Search.serializer(), search)
    }
    path == "searches" -> {
      val new = CocoJson.decodeFromString(SavedSearch.serializer(), body)
      search = search.copy(searches = search.searches.filter { it.id != new.id } + new)
      CocoJson.encodeToString(SavedSearch.serializer(), new)
    }
    path.startsWith("searches/") -> {
      val old = search.searches.first { it.id == path.substringAfter('/') }
      val new = if (method == HttpMethod.Delete) null else CocoJson.decodeFromJsonElement(
        SavedSearch.serializer(), JsonObject(CocoJson.encodeToJsonElement(SavedSearch.serializer(), old).jsonObject + CocoJson.parseToJsonElement(body).jsonObject),
      )
      search = search.copy(searches = search.searches.mapNotNull { if (it.id == old.id) new else it })
      new?.let { CocoJson.encodeToString(SavedSearch.serializer(), it) } ?: """{"ok":true}"""
    }
    path == "settings" -> CocoJson.encodeToString(Settings.serializer(), settings)
    path == "connect" -> CocoJson.encodeToString(Connecting.serializer(), Connecting("https://jobs.example.com/mcp", listOf(ConnectWay("Claude Code", listOf("Run the command", "Approve it"), "claude mcp add made-up"))))
    path == "website-hook" || path == "website-hook/send" -> {
      if (method == HttpMethod.Put) hook = CocoJson.decodeFromString(WebsiteHook.serializer(), body).let { it.copy(secret = if (it.url.isEmpty()) "" else "made-up-secret") }
      if (method == HttpMethod.Post) hook = hook.copy(sentAt = if (hookProblem.isEmpty()) 1_766_300_000_000 else null, problem = hookProblem)
      CocoJson.encodeToString(WebsiteHook.serializer(), hook)
    }
    path == "guide" -> "# Coco Jobs: guide for ${agents.firstOrNull { it.id == query["agent"] }?.name ?: "an agent with every right"}"
    path == "me" -> """{"user":{"id":1,"username":"owner","kind":"owner"},"agents":${agents.count { it.revokedAt == null }},"files":$files,"ai":true}"""
    path == "agents" && method == HttpMethod.Post -> {
      val new = CocoJson.decodeFromString(AgentChange.serializer(), body)
      val made = Agent("a${agents.size + 1}", new.name, new.rights, createdAt = 1_766_300_000_000)
      agents = agents + made
      CocoJson.encodeToString(CreatedAgent.serializer(), CreatedAgent(made, "ck_made_up_key", "Made-up briefing for ${made.name}, key ck_made_up_key", "Made-up MCP setup, key ck_made_up_key"))
    }
    path == "agents" -> CocoJson.encodeToString(AgentsResponse.serializer(), AgentsResponse(agents))
    path.startsWith("agents/") -> {
      val id = path.substringAfter('/')
      agents = agents.map { a ->
        when {
          a.id != id -> a
          method == HttpMethod.Delete -> a.copy(revokedAt = 1_766_400_000_000)
          else -> CocoJson.decodeFromString(AgentChange.serializer(), body).let { a.copy(name = it.name, rights = it.rights) }
        }
      }
      CocoJson.encodeToString(Agent.serializer(), agents.first { it.id == id })
    }
    else -> null
  }

  private fun listed() = profile.copy(
    entries = details.values.map { it.copy(counts = EntryCounts(it.material.size, it.bullets.size, it.documents.size), material = emptyList(), bullets = emptyList(), documents = emptyList()) },
  )

  private fun material(id: String) = (profile.general + details.values.flatMap { it.material }).firstOrNull { it.id == id }

  private fun put(m: Material) {
    val entryId = m.entryId
    if (entryId == null) profile = profile.copy(general = profile.general + m)
    else details[entryId] = details.getValue(entryId).let { it.copy(material = it.material + m) }
  }

  private fun remove(id: String) {
    profile = profile.copy(general = profile.general.filter { it.id != id })
    details.replaceAll { _, e -> e.copy(material = e.material.filter { it.id != id }, bullets = e.bullets.filter { it.id != id }) }
  }

  private companion object {
    val JSON = headersOf("Content-Type", "application/json")
  }
}

/** A made-up career for the tests. */
val SHOP = Entry(
  "e1", JOB, true,
  EntryData(organization = "Example Shop", title = "Backend developer", start = "2023-04", weeklyHours = 40.0, location = "Yerevan", reference = "Dana Example, dana@example.org"),
  material = listOf(
    Material("m1", "e1", "Moved the checkout to a queue.", createdAt = 1_766_000_000_000),
    Material("m2", "e1", "Cut the build from 20 to 6 minutes.", "Repo reader", MaterialSource("example/shop", "abc123", "https://example.org/abc123"), createdAt = 1_766_100_000_000),
  ),
  bullets = listOf(Bullet("b1", "e1", "Made checkout survive traffic peaks", BY_AI, sources = listOf("m1"), skills = listOf("Kotlin", "Queues"), angle = "reliability")),
  documents = listOf(Document("d1", "e1", "Reference letter.pdf", "application/pdf", 1_250_000, 1_766_000_000_000)),
)

/** Made-up jobs, one in each state that matters. */
val MAPS = Job(
  "j1", "Kotlin developer for the maps team", "Example Maps", "Yerevan or remote", "unknown", FOUND, verdict = "apply",
  verdictLine = "Maps, Kotlin and a small team, which is what you asked for", postedOn = "2026-12-20", createdAt = 1_766_200_000_000,
  url = "https://jobs.example.org/kotlin", source = "Example board", language = "English", deadline = "2027-01-31",
  posting = "We make maps.\n\nYou write Kotlin.", reasons = listOf("Kotlin is the main language", "Remote is fine"), foundBy = "Morning searcher",
  run = RunRef("r1", "Morning search"), research = Research("Maps for hikers", "Kotlin", "unknown", contactsNote = "Only one person could be found", researchedAt = 1_766_210_000_000),
  contacts = listOf(Contact("c1", "Robin Example", "Lead developer", "https://example.org/robin", "Gives talks about maps", "You both made a map", own = false)),
  cv = Cv("jh-desk", "jh-desk@example.org", "https://alex.example.org/jh-desk", "Backend developer", Intro("i1", "Maps", "I make **maps**{circle} people use."), listOf(CvEntry("e1", "Backend developer", listOf(Bullet("b1", "e1", "Made checkout survive traffic peaks")))), pdf = PdfInfo("abc", 84_000)),
  answers = listOf(FormAnswer("q1", "Why us?", "I walk a lot.", BY_OWNER)), notes = listOf(Note("n1", "They answer slowly", "Morning searcher", createdAt = 1_766_220_000_000)),
  nextStep = "An agent judges it next.",
  activity = listOf(Activity(7, 1_766_200_000_000, "Morning searcher", "job.add", "found", "Found Kotlin developer for the maps team, Example Maps", "j1", "r1")),
)
val SENT = Job("j2", "Backend developer", "Example Bank", "Berlin", "60 000 EUR", SUBMITTED, verdict = "apply", verdictLine = "Good pay, dull work", submittedAt = 1_766_100_000_000)
val LINK_ONLY = Job("j3", status = FOUND, url = "https://www.example.com/jobs/9", needsDetails = true)

/** Made-up items of Today, one of each type. */
private val MAPS_REF = JobRef("j1", "Kotlin developer for the maps team", "Example Maps", "https://jobs.example.org/kotlin")
val REWRITE_LINE = TodayItem(
  "t1", "rewrite", job = MAPS_REF, title = "Write a line about Backend developer in your words", why = "Only your own words go on a CV", createdAt = 1_766_300_000_000,
  data = ItemData(kind = "bullet", draft = "Made checkout survive traffic peaks", sources = SHOP.material.take(1), entry = EntryRef("e1", "Backend developer")),
)
val REWRITE_ANSWER = TodayItem(
  "t2", "rewrite", job = MAPS_REF, title = "Check the answer to: Why us?", why = "An agent drafted it", data = ItemData(kind = "answer", draft = "Because of maps.", question = "Why us?"),
)
val QUESTION = TodayItem(
  "t3", "answer", job = MAPS_REF, title = "How many people used it?", why = "The form asks for numbers",
  data = ItemData(question = "How many people used it?", reason = "The form asks for numbers"),
)
val TO_SUBMIT = TodayItem(
  "t4", "submit", job = MAPS_REF, title = "Submit the application", why = "The CV and the cover letter are ready",
  data = ItemData(url = "https://jobs.example.org/kotlin", details = listOf(Detail("Email", "jh-desk@example.org")), pdf = PdfInfo("abc", 84_000), letter = "Dear Example Maps team,", answers = listOf(FormAnswer(question = "Why us?", text = "I walk a lot.")), left = listOf(FormQuestion("Expected pay", required = true)), formSeen = false, deadline = "2027-01-31"),
)
val TO_MAIL = TodayItem(
  "t4", "submit", job = MAPS_REF, title = "Send the application by email", why = "Your email and the CV are ready",
  data = ItemData(url = "https://jobs.example.org/kotlin", pdf = PdfInfo("abc", 84_000), letter = "Hi,\n\nI built a map.", mail = MailTo("jobs@example.org", "Engineer, Alex Example")),
)
val TO_WRITE_TO = TodayItem(
  "t5", "message", job = MAPS_REF, title = "Write to Robin Example, Lead developer", why = "You applied, and this person works there", data = ItemData(contact = MAPS.contacts.single()),
)
val TO_SAY = TO_WRITE_TO.copy(data = TO_WRITE_TO.data.copy(draft = "Hi Robin, I applied. How do you test maps?", reach = "https://www.linkedin.com/in/robin-example"))
val TO_FOLLOW_UP = TodayItem(
  "t6", "followup", job = MAPS_REF, title = "Follow up on your application", why = "There was no answer for a week", data = ItemData(submittedAt = 1_766_100_000_000, contacts = MAPS.contacts),
)
val TO_PREPARE = TodayItem("t7", "prepare", job = MAPS_REF, title = "Prepare for the interview", why = "You are invited")
val WORK_FAILED = TodayItem("t8", "failed", "update", MAPS_REF, "Work failed", "It was tried 3 times", 1_766_300_000_000, ItemData(text = "Research: the site can't be read"))
val GOT_REJECTED = TodayItem("t9", "rejected", "update", MAPS_REF, "Rejected", "", 1_766_300_000_000, ItemData(text = "They chose somebody else"))

val IT_REMOTE = SavedSearch("s1", kinds = listOf("IT"), workplace = "remote")
