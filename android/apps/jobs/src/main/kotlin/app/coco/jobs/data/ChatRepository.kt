package app.coco.jobs.data

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A job that an answer of Coco's is about. */
@Serializable data class ChatJob(val id: String, val title: String = "", val company: String = "", val status: String = FOUND)

/** One message to Coco and what came of it. */
@Serializable
data class Exchange(
  val id: String,
  val said: String = "",
  /** Null while Coco is at it. */
  val reply: String? = null,
  /** What it is at. */
  val doing: String = "",
  /** What it did, in order. */
  val did: List<Activity> = emptyList(),
  val jobs: List<ChatJob> = emptyList(),
  val createdAt: Long = 0,
)

@Serializable data class Chat(val chat: List<Exchange> = emptyList())
@Serializable data class NewMessage(val id: String, val text: String)

/** What wasn't sent, with why: it belongs in the field again. */
data class Unsent(val text: String, val why: String)

/** The talk with Coco about all the jobs, as last seen. [changed] runs when Coco did something. */
class ChatRepository(seen: SeenStore, private val scope: CoroutineScope, io: CoroutineContext = Dispatchers.IO, private val api: () -> JobsApi, private val changed: suspend () -> Unit) {
  private val held = Held(seen, "chat", Chat.serializer(), io) { api().chat() }
  private val _sending = MutableStateFlow<Exchange?>(null)
  private val _unsent = MutableStateFlow<Unsent?>(null)

  /** Oldest first; null until anything is known. */
  val chat: StateFlow<Chat?> = held.state

  /** What is on its way. It goes on when its screen is left. */
  val sending: StateFlow<Exchange?> = _sending.asStateFlow()
  val unsent: StateFlow<Unsent?> = _unsent.asStateFlow()

  suspend fun refresh() {
    val before = held.state.value?.chat?.lastOrNull()
    held.refresh()
    // It was answered while nobody waited for it.
    val now = held.state.value?.chat?.firstOrNull { it.id == before?.id }
    if (before?.reply == null && now?.reply != null && now.did.isNotEmpty() && _sending.value == null) changed()
  }

  /** Says [text] to Coco, one message at a time; false while the one before isn't answered. */
  fun send(text: String, at: Long = System.currentTimeMillis()): Boolean {
    val message = Exchange(newId(), text, createdAt = at)
    if (!_sending.compareAndSet(null, message)) return false
    _unsent.value = null
    scope.launch {
      val failed = failure {
        val answered = api().ask(NewMessage(message.id, text))
        held.set(Chat(held.state.value?.chat.orEmpty().filter { it.id != answered.id } + answered))
        if (answered.did.isNotEmpty()) changed()
      }
      // It may have arrived all the same: then Coco answers it, and only the waiting was cut off.
      if (failed != null) {
        failure { held.refresh() }
        if (held.state.value?.chat.orEmpty().none { it.id == message.id }) _unsent.value = Unsent(text, failed)
      }
      _sending.value = null
    }
    return true
  }

  /** It is in the field again. */
  fun takenBack() = _unsent.update { null }

  fun clear() {
    held.clear()
    _unsent.value = null
  }
}
