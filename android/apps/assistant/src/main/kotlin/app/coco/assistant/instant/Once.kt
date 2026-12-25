package app.coco.assistant.instant

import app.coco.assistant.Phone
import app.coco.assistant.data.Action
import kotlinx.coroutines.CompletableDeferred

/** Who has recognised a command. Several do for the same sentence, one after the other. */
enum class Source { Phone, Transcript, Server }

/** Makes one sentence do something only once: who recognises it later gets the outcome of the first. */
class Once(private val now: () -> Long) {
  private class Task(val action: Action, val at: Long, val by: MutableSet<Source>, val outcome: CompletableDeferred<Phone.Outcome>)

  private val tasks = ArrayDeque<Task>()

  /** Calls [start] if this is new. The result is what came, or will come, of it. */
  @Synchronized fun run(action: Action, source: Source, start: (CompletableDeferred<Phone.Outcome>) -> Unit): CompletableDeferred<Phone.Outcome> {
    tasks.removeAll { now() - it.at > SAME_SENTENCE_MS }
    // The oldest first: the others may be late with two sentences.
    tasks.firstOrNull { same(it.action, action) && source !in it.by }?.let {
      it.by += source
      return it.outcome
    }
    return CompletableDeferred<Phone.Outcome>().also {
      tasks += Task(action, now(), mutableSetOf(source), it)
      start(it)
    }
  }

  private fun same(a: Action, b: Action) = if (a is Action.OpenApp && b is Action.OpenApp) a.name.equals(b.name, ignoreCase = true) else a == b

  private companion object {
    /** The server hears the first sentence only once the call is connected. */
    const val SAME_SENTENCE_MS = 10_000L
  }
}
