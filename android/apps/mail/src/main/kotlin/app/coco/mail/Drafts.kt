package app.coco.mail

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.coco.core.auth.CocoAuth
import app.coco.core.network.ApiException
import app.coco.core.network.CocoJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A file of a draft. One with a [source] comes from a mail that is being forwarded; the server fetches it itself. */
@Serializable
data class DraftFile(val id: String, val name: String, val type: String, val size: Long, val source: FileSource? = null)

/** The mail that is answered ([kind] "reply") or forwarded ("forward"): who wrote it, the lines that introduce it, its words. The server puts it under the text. */
@Serializable
data class Quote(val kind: String, val name: String, val head: String, val text: String)

@Serializable
data class FileSource(val account: Int, val message: String, val attachment: String)

/**
 * A mail being written, as the server has it too (docs/mail/API.md §5). [from] is the address to send as, on an own domain;
 * null for an account's own. [state]: "draft", "queued" and "sending" on the server, "waiting" for a connection here.
 */
@Serializable
data class Draft(
  val id: String = "",
  val account: Int? = null,
  val from: String? = null,
  val to: String = "",
  val cc: String = "",
  val bcc: String = "",
  val subject: String = "",
  val text: String = "",
  val marks: List<Mark> = emptyList(),
  val quote: Quote? = null,
  val inReplyTo: String? = null,
  val references: String? = null,
  val threadId: String? = null,
  val files: List<DraftFile> = emptyList(),
  val rev: Int = 0,
  val state: String = "draft",
  val error: String? = null,
  val updatedAt: Long = 0,
) {
  /** What the person wrote, without how far it got. */
  val content get() = copy(id = "", rev = 0, state = "draft", error = null, updatedAt = 0)
  /** The files beside the text: the others are images in it. */
  val attached get() = marks.mapNotNullTo(HashSet()) { it.file }.let { shown -> files.filter { it.id !in shown } }
  /** The text on one line of a list. */
  val firstWords get() = text.replace(IMAGE, ' ').trim().lineSequence().first()
  val isBlank get() = listOf(to, cc, bcc, subject, text).all { it.isBlank() } && files.isEmpty() && quote == null
}

@Serializable
data class DraftList(val items: List<Draft> = emptyList())

@Serializable
data class Saved(val rev: Int)

/** A mail that wasn't sent although the person believes so: which, and what to tell them. */
data class Unsent(val id: String, val message: String)

const val MAX_FILES_BYTES = 25L * 1024 * 1024

/**
 * Everything being written, on this phone first: each change is kept here at once and brought to the server when there is
 * a connection, so nothing that was written is lost, and a mail sent without one goes out later. What the server doesn't
 * have yet is in [dir], a file for each draft and its attachments beside it.
 */
class DraftBox(private val dir: File, private val api: () -> MailApi, private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
  /**
   * A draft the server doesn't have like this yet. [send]: it is to go out. [asked]: the server was told so, and may have
   * done it even if no answer came back. [unsure]: likewise a version that may have been saved. [refused] for a reason, it
   * waits for a change.
   */
  @Serializable
  private data class Kept(
    val draft: Draft,
    val rev: Int = 0,
    val send: Boolean = false,
    val asked: Boolean = false,
    val discarded: Boolean = false,
    val unsure: Draft? = null,
    val uploaded: Set<String> = emptySet(),
    val copyOf: String? = null,
    val refused: String? = null,
  )

  private val kept = MutableStateFlow(readKept())
  private val server = MutableStateFlow(read(File(dir, SERVER))?.let { decode(ListSerializer(Draft.serializer()), it) }.orEmpty())
  /** Drafts that went on under another id, because theirs was changed or sent on another device. */
  private val moved = ConcurrentHashMap<String, String>()
  private val syncing = Mutex()
  /** Files that were just added, until the draft that has them is kept. Changed, like the files' folders, holding [filing]. */
  private val fresh = HashSet<String>()
  private val filing = Any()
  private var soon: Job? = null

  private val _unsent = MutableSharedFlow<Unsent>(extraBufferCapacity = 8)
  val unsent: SharedFlow<Unsent> = _unsent

  /** Every draft, newest first; what is newer here is shown as it is here. */
  val drafts: StateFlow<List<Draft>> = combine(kept, server) { kept, server -> merged(kept, server) }.stateIn(scope, SharingStarted.Eagerly, merged(kept.value, server.value))

  init {
    File(dir, "files").listFiles().orEmpty().filter { it.name !in kept.value }.forEach { it.deleteRecursively() }
    // One write after the other, the newest state of each draft.
    scope.launch {
      var written = kept.value
      kept.collect { next ->
        (written.keys - next.keys).forEach { File(dir, "$it$JSON").delete(); tidy(it) }
        next.forEach { (id, k) -> if (written[id] != k) write(File(dir, "$id$JSON"), CocoJson.encodeToString(Kept.serializer(), k)) }
        written = next
      }
    }
  }

  /** The files of a draft that the server has now, or that is gone: all but those that were added to it since. */
  private fun tidy(id: String) = synchronized(filing) {
    val needed = fresh + kept.value[id]?.draft?.files.orEmpty().map { it.id }
    files(id).listFiles().orEmpty().filter { it.name !in needed }.forEach { it.delete() }
    files(id).delete() // only when nothing is left in it
  }

  private fun merged(kept: Map<String, Kept>, server: List<Draft>) =
    (kept.values.filter { !it.discarded }.map { it.draft.copy(rev = it.rev, state = if (it.send) "waiting" else "draft", error = it.refused) } + server.filter { it.id !in kept })
      .sortedByDescending { it.updatedAt }

  private tailrec fun idOf(id: String): String = when (val next = moved[id]) { null -> id; else -> idOf(next) }
  private fun change(id: String, f: (Kept) -> Kept) = kept.update { all -> all[id]?.let { all + (id to f(it)) } ?: all }

  /** The draft as it is now, whatever has become of its id. */
  fun find(id: String): Draft? = merged(kept.value, server.value).firstOrNull { it.id == idOf(id) }

  /** Written on. The server gets it a moment after the typing stops. */
  fun changed(draft: Draft) {
    keep(draft)
    soon?.cancel()
    soon = scope.launch { delay(SAVE_MS); sync() }
  }

  private fun keep(draft: Draft, send: Boolean = false) {
    val id = idOf(draft.id)
    val d = draft.copy(id = id, updatedAt = now())
    kept.update { all ->
      val k = all[id] ?: Kept(d, server.value.firstOrNull { it.id == id }?.rev ?: 0)
      all + (id to k.copy(draft = d, send = send, refused = null))
    }
    synchronized(filing) { fresh -= d.files.map { it.id }.toSet() }
  }

  /** To be sent: [sync] brings it to the server, which sends it a few seconds later. */
  fun send(draft: Draft) {
    soon?.cancel()
    keep(draft, send = true)
  }

  /** Takes back what is being sent, to write on: the draft. Too late, or no way to ask the server: an exception that says so. */
  suspend fun cancel(id: String): Draft = syncing.withLock {
    val at = idOf(id)
    val k = kept.value[at]
    if (k != null && !k.asked) {
      change(at) { it.copy(send = false) }
      return k.draft
    }
    val back = api().cancelDraft(at)
    server.update { all -> all.filter { it.id != at } + back }
    kept.update { it - at }
    back
  }

  fun discard(id: String) {
    soon?.cancel()
    val at = idOf(id)
    val there = server.value.firstOrNull { it.id == at }
    kept.update { all ->
      val k = all[at]
      if (k == null && there == null) all else all + (at to (k ?: Kept(there!!, there.rev)).copy(discarded = true, send = false))
    }
    scope.launch { sync() }
  }

  /** Keeps a copy of a picked or shared file for [draft]; null when that would be more than a mail can carry. */
  fun addFile(draft: Draft, name: String, type: String, content: InputStream): DraftFile? {
    val f = DraftFile(UUID.randomUUID().toString(), name, type, 0)
    val room = MAX_FILES_BYTES - draft.files.sumOf { it.size }
    var size = 0L
    val (file, stream) = synchronized(filing) {
      fresh += f.id
      val file = File(files(idOf(draft.id)), f.id)
      file.parentFile?.mkdirs()
      file to file.outputStream()
    }
    var whole = false
    try {
      stream.use { out ->
        val buffer = ByteArray(64 * 1024)
        while (size <= room) {
          val n = content.read(buffer).takeIf { it >= 0 } ?: break
          out.write(buffer, 0, n)
          size += n
        }
      }
      whole = size <= room
    } finally {
      synchronized(filing) {
        // The draft may have gone on under another id meanwhile.
        val at = File(files(idOf(draft.id)), f.id)
        if (!whole) { fresh -= f.id; file.delete(); at.delete() }
        else if (at != file) { at.parentFile?.mkdirs(); file.copyTo(at, overwrite = true); file.delete() }
      }
    }
    if (!whole) return null
    return f.copy(size = size)
  }

  /** What is in a file of [draft]: this phone's own copy, or the server's. */
  suspend fun content(draft: String, file: String): ByteArray {
    val at = idOf(draft)
    return withContext(Dispatchers.IO) { File(files(at), file).takeIf { it.exists() }?.readBytes() } ?: api().draftFile(at, file)
  }

  /** The server's drafts again. */
  suspend fun refresh() {
    val before = server.value.associateBy { it.id }
    val items = api().drafts()
    server.value = items
    write(File(dir, SERVER), CocoJson.encodeToString(ListSerializer(Draft.serializer()), items))
    items.filter { d -> d.error != null && before[d.id].let { it != null && it.error != d.error } }.forEach { tell(it, it.error!!) }
  }

  private fun tell(d: Draft, why: String) { _unsent.tryEmit(Unsent(d.id, "“${d.subject.ifBlank { "(no subject)" }}” wasn't sent: $why It is in your drafts.")) }

  /** Brings the server everything it doesn't have. False when that needs a connection, or a server, that isn't there. */
  suspend fun sync(): Boolean = syncing.withLock {
    var reached = true
    val seen = HashSet<Pair<String, Kept>>()
    // What is written meanwhile goes too, until nothing is left that wasn't tried.
    while (reached) {
      val (id, k) = kept.value.entries.firstOrNull { (id, k) -> k.refused == null && (id to k) !in seen } ?: break
      seen += id to k
      reached = try { bring(id); true } catch (e: IOException) { false }
    }
    reached
  }

  /** Brings one draft to the server. An IOException when it couldn't be reached. */
  private suspend fun bring(start: String) {
    var id = start
    var forks = 0
    while (true) {
      val k = kept.value[id] ?: return
      try {
        if (k.discarded) {
          if (k.rev > 0 || k.unsure != null) api().deleteDraft(id)
          return done(id, null)
        }
        if (!k.asked) {
          val missing = k.draft.files.filter { it.source == null && it.id !in k.uploaded && File(files(id), it.id).exists() }
          // The server takes files for a draft it knows, and lists them once it has them.
          if (missing.isNotEmpty() && k.rev == 0) save(id, k.draft.copy(files = k.draft.files - missing.toSet()))
          for (f in missing) {
            api().uploadDraftFile(id, f.id, File(files(id), f.id))
            change(id) { it.copy(uploaded = it.uploaded + f.id) }
          }
          save(id, k.draft)
          val after = kept.value[id] ?: return
          if (after.draft != k.draft || after.discarded || after.send != k.send) continue // written on meanwhile
          if (!k.send) return done(id, k.draft.copy(rev = after.rev))
          change(id) { it.copy(asked = true) }
        }
        api().sendDraft(id)
        return done(id, k.draft.copy(rev = kept.value[id]?.rev ?: k.rev, state = "queued"))
      } catch (e: ApiException) {
        when {
          e.isTemporary || e.isUnauthorized -> throw IOException(e)
          e.status == 409 && !k.asked && forks++ < 3 -> id = fork(id)
          kept.value[id]?.asked == true -> { done(id, k.draft.copy(rev = kept.value[id]?.rev ?: k.rev)); tell(k.draft, e.message.orEmpty()); return }
          else -> { change(id) { it.copy(send = false, refused = e.message) }; if (k.send) tell(k.draft, e.message.orEmpty()); return }
        }
      }
    }
  }

  /** The server has it: [now] is how, null for not any more. */
  private fun done(id: String, now: Draft?) {
    server.update { all -> all.filter { it.id != id } + listOfNotNull(now) }
    kept.update { it - id }
  }

  private suspend fun save(id: String, draft: Draft) {
    // The last version may have arrived without its answer coming back. Said again first, it isn't taken for another device's.
    val unsure = kept.value[id]?.unsure
    if (unsure != null && unsure.content != draft.content) put(id, unsure)
    put(id, draft)
  }

  private suspend fun put(id: String, draft: Draft) {
    val k = kept.value[id] ?: return
    try {
      val rev = api().saveDraft(id, draft, k.rev, k.copyOf)
      change(id) { it.copy(rev = rev, unsure = null) }
    } catch (e: Exception) {
      change(id) { it.copy(unsure = draft.takeIf { e is IOException || e is CancellationException }) }
      throw e
    }
  }

  /** Changed, sent or discarded on another device: what was written here goes on as a draft of its own. */
  private fun fork(id: String): String {
    val next = UUID.randomUUID().toString()
    synchronized(filing) {
      files(id).takeIf { it.exists() }?.copyRecursively(files(next), overwrite = true)
      moved[id] = next
    }
    kept.update { all ->
      val k = all[id] ?: return@update all
      all - id + (next to k.copy(draft = k.draft.copy(id = next), rev = 0, unsure = null, uploaded = emptySet(), copyOf = id))
    }
    return next
  }

  /** Whether something written is only on this phone, after trying to bring it to the server. */
  suspend fun hasUnsaved(): Boolean {
    withTimeoutOrNull(SYNC_MS) { sync() }
    return kept.value.values.any { !it.discarded }
  }

  /** Signed out by the person: nothing of the account stays on the phone. */
  fun clear() {
    kept.value = emptyMap()
    server.value = emptyList()
    File(dir, SERVER).delete()
  }

  /** The person who is signed in. Signed out by the server, what was written stays for when they are back, and for them only. */
  fun belongsTo(user: String) {
    val owner = File(dir, OWNER)
    if (read(owner).let { it != null && it != user }) clear()
    write(owner, user)
  }

  private fun files(id: String) = File(File(dir, "files"), id)
  private fun read(f: File) = runCatching { f.readText() }.getOrNull()
  private fun <T> decode(s: kotlinx.serialization.KSerializer<T>, text: String): T? = runCatching { CocoJson.decodeFromString(s, text) }.getOrNull()
  private fun readKept() = dir.listFiles { f -> f.name.endsWith(JSON) && f.name != SERVER }.orEmpty().mapNotNull { f -> read(f)?.let { decode(Kept.serializer(), it) } }.associateBy { it.draft.id }

  @Synchronized private fun write(f: File, text: String) {
    dir.mkdirs()
    val next = File(dir, "${f.name}.new")
    next.writeText(text)
    next.renameTo(f)
  }

  private companion object {
    const val JSON = ".json"
    const val SERVER = "server.json"
    const val OWNER = "owner"
    const val SAVE_MS = 1_000L
    const val SYNC_MS = 5_000L
  }
}

/** Brings the drafts to the server, and sends what waits, also when the app is closed: as soon as there is a connection. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    if (!CocoAuth.account.isSignedIn) return Result.success()
    if (!Mail.drafts.sync()) return Result.retry()
    runCatching { Mail.drafts.refresh() }.onFailure { Log.w("Outbox", "Couldn't ask for the drafts", it) }
    return Result.success()
  }

  companion object {
    fun start(context: Context) {
      val request = OneTimeWorkRequestBuilder<OutboxWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("drafts", ExistingWorkPolicy.KEEP, request)
    }
  }
}
