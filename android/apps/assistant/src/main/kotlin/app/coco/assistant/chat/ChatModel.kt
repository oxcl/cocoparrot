package app.coco.assistant.chat

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.coco.assistant.AssistantApp
import app.coco.assistant.Phone
import app.coco.assistant.call.CallState.Turn
import app.coco.assistant.call.Problem
import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Conversation
import app.coco.assistant.data.Role
import app.coco.assistant.data.Written
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.TimeZone
import java.util.UUID

/** The open conversation. A new one has an [id] at once, but exists on the server only once something was said in it. */
data class ChatState(
  val id: String = UUID.randomUUID().toString(),
  val turns: List<Turn> = emptyList(),
  val loading: Boolean = false,
  /** Coco is thinking or writing. */
  val answering: Boolean = false,
  val problem: Problem? = null,
)

/** The conversations with Coco: the open one, written in or read, and the list of all. */
class ChatModel(app: Application, private val api: AssistantApi, private val prompt: () -> String?) : AndroidViewModel(app) {
  constructor(app: Application) : this(app, (app as AssistantApp).api, { app.settings.prompt.ifBlank { null } })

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

  /** What Coco asks the phone to do. */
  private val _tasks = Channel<Phone.Task>(Channel.BUFFERED)
  val tasks = _tasks.receiveAsFlow()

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
        val turns = api.conversation(id).messages.map { Turn(it.role, it.text) }
        change(id) { it.copy(turns = turns, loading = false, problem = if (it.loading) null else it.problem) }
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
      try {
        api.chat(Written(id, text, TimeZone.getDefault().id, prompt())) { event ->
          when (event) {
            is CallEvent.Speaking -> change(id) { it.answered(before) { said -> said + event.text } }
            is CallEvent.Said -> change(id) { it.answered(before) { event.text } }
            is CallEvent.Do -> obey(event)
            is CallEvent.Failed -> problem = Problem.of(event)
            is CallEvent.Answer -> Unit
          }
        }
      } catch (e: Exception) {
        problem = problemOf(e)
      } finally {
        val unanswered = (live ?: state).let { it.id == id && it.turns.size == before + 1 }
        change(id) { it.copy(turns = if (unanswered) it.turns.take(before) else it.turns, answering = false, problem = problem) }
        // The server doesn't keep a question without an answer either: it can be sent again.
        if (unanswered && state.id == id) draft = listOf(text, draft).filter(String::isNotBlank).joinToString("\n")
        if (live?.id == id) live = null
        list()
      }
    }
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
    answer?.cancel()
    listing?.cancel()
    live = null
    new()
    draft = ""
    conversations = null
  }

  private fun obey(event: CallEvent.Do) {
    viewModelScope.launch {
      val task = Phone.Task(event.action)
      _tasks.send(task)
      val (ok, text) = task.outcome.await()
      try {
        api.done(event.id, ok, text)
      } catch (e: Exception) {
        problemOf(e) // the server goes on without it
      }
    }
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
