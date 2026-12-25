package app.coco.assistant.chat

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.coco.assistant.AssistantApp
import app.coco.assistant.MainActivity
import app.coco.assistant.Phone
import app.coco.assistant.call.CallState.Turn
import app.coco.assistant.call.Problem
import app.coco.assistant.data.Action
import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Conversation
import app.coco.assistant.data.Role
import app.coco.assistant.data.Step
import app.coco.assistant.data.Written
import app.coco.assistant.screen.Floating
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.TimeZone
import java.util.UUID

/** The open conversation. A new one has an [id] at once, but exists on the server only once something was said in it. */
data class ChatState(
  val id: String = UUID.randomUUID().toString(),
  val turns: List<Turn> = emptyList(),
  /** What Coco did, by how many [turns] came before it. */
  val steps: Map<Int, List<Step>> = emptyMap(),
  val loading: Boolean = false,
  /** Coco is thinking or writing. */
  val answering: Boolean = false,
  val problem: Problem? = null,
)

/** The conversations with Coco: the open one, written in or read, and the list of all. */
class ChatModel(app: Application, private val api: AssistantApi, private val phone: suspend (Action) -> Phone.Outcome, private val prompt: () -> String?) : AndroidViewModel(app) {
  constructor(app: Application) : this(app, (app as AssistantApp).api, app.phone::run, { app.settings.prompt.ifBlank { null } })

  var state by mutableStateOf(ChatState())
    private set
  var draft by mutableStateOf("")

  /** The latest first; null until they are known. */
  var conversations by mutableStateOf<List<Conversation>?>(null)
    private set
  var hasMore by mutableStateOf(false)
    private set

  /** What went wrong with the list or with deleting. */
  var error by mutableStateOf<String?>(null)

  /** Whether the app is on the screen. While it isn't, an answer that uses the phone is seen in Coco's bar over the other apps. */
  var inSight = true
    set(value) {
      field = value
      float()
    }

  /** Coco uses the phone for the answer that is being written. */
  private var working = false

  private fun float(note: String? = null) {
    val app = getApplication<Application>() as? AssistantApp ?: return
    app.writing.value = when {
      inSight -> null
      note != null -> Floating(Floating.Status.Done, note, ::show) { app.writing.value = null }
      working -> Floating(Floating.Status.Working, null, ::show) { answer?.cancel() }
      else -> app.writing.value?.takeIf { it.status == Floating.Status.Done }
    }
  }

  private fun show() = getApplication<Application>().let { app ->
    ((app as? AssistantApp)?.screen?.service?.value ?: app).startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }

  /** The conversation that is being answered, which may not be the open one. */
  private var live: ChatState? = null
  private var answer: Job? = null
  private var loading: Job? = null
  private var listing: Job? = null

  private fun change(id: String, how: (ChatState) -> ChatState) {
    live = live?.let { if (it.id == id) how(it) else it }
    if (state.id == id) state = how(state)
  }

  fun new() {
    loading?.cancel()
    state = ChatState()
  }

  fun open(id: String) {
    loading?.cancel()
    state = live?.takeIf { it.id == id } ?: ChatState(id, loading = true)
    if (state.loading) load()
  }

  /** Brings everything up to date: something may have been said by voice, or on another device. */
  fun refresh() {
    list()
    if (!state.answering && loading?.isActive != true) load()
  }

  private fun load() {
    val id = state.id
    loading = viewModelScope.launch {
      try {
        val all = api.conversation(id)
        val turns = all.messages.map { Turn(it.role, it.text) }
        val steps = all.steps.groupBy { step -> all.messages.count { it.at <= step.at } }
        change(id) { it.copy(turns = turns, steps = steps, loading = false, problem = if (it.loading) null else it.problem) }
      } catch (e: Exception) {
        val problem = problemOf(e)
        // One that nobody has said anything in yet isn't there. What is on the screen already stays.
        val new = (e as? ApiException)?.status == 404
        change(id) { it.copy(loading = false, problem = if (it.loading && !new) problem else it.problem) }
      }
    }
  }

  private fun list(before: Long? = null) {
    listing?.cancel()
    listing = viewModelScope.launch {
      try {
        val page = api.conversations(before)
        conversations = if (before == null) page else conversations.orEmpty() + page
        hasMore = page.size >= PAGE
        error = null
      } catch (e: Exception) {
        problemOf(e)
        error = "Couldn't load your conversations."
      }
    }
  }

  fun more() = list(conversations?.lastOrNull()?.updatedAt)

  fun send() {
    val text = draft.trim()
    if (text.isEmpty() || state.answering || state.loading) return
    loading?.cancel()
    answer?.cancel() // in another conversation: the server answers one at a time
    draft = ""
    val before = state.turns.size
    state = state.copy(turns = state.turns + Turn(Role.User, text), answering = true, problem = null)
    val id = state.id
    live = state
    answer = viewModelScope.launch {
      var problem: Problem? = null
      var complete = false
      try {
        api.chat(Written(id, text, TimeZone.getDefault().id, prompt())) { event ->
          when (event) {
            is CallEvent.Speaking -> change(id) { it.answered(before) { said -> said + event.text } }
            is CallEvent.Said -> change(id) { it.answered(before) { event.text } }
            is CallEvent.Do -> launch { obey(event) }
            is CallEvent.Failed -> problem = Problem.of(event) ?: Problem.Failed
            else -> Unit // only by voice
          }
        }
        complete = problem == null
      } catch (e: Exception) {
        problem = problemOf(e)
      } finally {
        val unanswered = (live ?: state).let { it.id == id && it.turns.size == before + 1 }
        change(id) { it.copy(turns = if (unanswered) it.turns.take(before) else it.turns, answering = false, problem = problem) }
        // The server doesn't keep a question without an answer either: it can be sent again.
        if (unanswered && state.id == id) draft = listOf(text, draft).filter(String::isNotBlank).joinToString("\n")
        val said = live?.takeIf { it.id == id }?.turns?.lastOrNull()?.takeIf { it.role == Role.Assistant }?.text
        if (live?.id == id) live = null
        val worked = working
        working = false
        float(if (worked) said ?: "Coco has stopped." else null)
        list()
        if (complete && state.id == id) load() // with what was done for it
      }
    }
  }

  suspend fun picture(step: String): ByteArray = api.picture(step)

  /** The open conversation as one file; null when it can't be had. */
  suspend fun report(): ByteArray? = try {
    api.report(state.id)
  } catch (e: Exception) {
    problemOf(e)
    error = "Couldn't load the whole conversation."
    null
  }

  /** Ends the answer; what is there of it stays. */
  fun stop() {
    if (state.answering) answer?.cancel()
  }

  fun delete(id: String) {
    if (live?.id == id) answer?.cancel()
    viewModelScope.launch {
      try {
        api.deleteConversation(id)
        conversations = conversations?.filter { it.id != id }
        if (state.id == id) new()
      } catch (e: Exception) {
        problemOf(e)
        error = "Couldn't delete the conversation."
      }
    }
  }

  /** Forgets everything on this phone, for signing out. */
  fun clear() {
    getApplication<Application>().let { (it as? AssistantApp)?.call?.stop() }
    answer?.cancel()
    listing?.cancel()
    live = null
    new()
    draft = ""
    conversations = null
  }

  private suspend fun obey(event: CallEvent.Do) {
    working = true
    float()
    val (ok, text, picture) = phone(event.action)
    try {
      api.done(event.id, ok, text, picture)
    } catch (e: Exception) {
      problemOf(e) // the server goes on without it
    }
    getApplication<Application>().let { (it as? AssistantApp)?.keepPicture(event, Phone.Outcome(ok, text, picture)) }
  }

  private fun problemOf(e: Exception): Problem = when {
    e is CancellationException -> throw e
    e is IOException -> Problem.Offline
    (e as? ApiException)?.isUnauthorized == true -> Problem.SignIn
    else -> Problem.Failed.also { Log.w("Coco", "The chat failed", e) }
  }

  private companion object {
    /** How many conversations the server gives at once. */
    const val PAGE = 50
  }
}

/** With the answer to the question at [question], which begins with its first words. */
private fun ChatState.answered(question: Int, text: (String) -> String): ChatState {
  val said = turns.getOrNull(question + 1)?.text.orEmpty()
  return copy(turns = turns.take(question + 1) + Turn(Role.Assistant, text(said).trimStart()))
}
