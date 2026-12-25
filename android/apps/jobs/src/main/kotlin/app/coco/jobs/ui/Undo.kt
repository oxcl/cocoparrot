package app.coco.jobs.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import app.coco.core.ui.CocoSnackbarHost
import app.coco.core.ui.showMessage
import app.coco.jobs.data.Change
import app.coco.jobs.data.Overtaken
import app.coco.jobs.data.failure
import app.coco.jobs.data.reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

val LocalUndo = staticCompositionLocalOf<UndoBar> { error("No UndoBar provided") }

/**
 * The line at the bottom that says what was done and offers "Undo" (or says what failed). One for the whole app: every
 * screen shows it with [Host], so it stays when the screen that made the change closes. [takeBack] undoes a change.
 */
class UndoBar(private val host: SnackbarHostState, private val scope: CoroutineScope, private val takeBack: suspend (Change) -> Unit) {
  @Composable
  fun Host() = CocoSnackbarHost(host)

  /** Says [message], which may be a [problem]; the latest message replaces the one before. */
  fun tell(message: String, problem: Boolean = false) {
    host.currentSnackbarData?.dismiss()
    scope.launch { host.showMessage(message, problem, duration = SnackbarDuration.Long) }
  }

  /** Undoes [change], runs [undone] when that worked, then [after] in any case. */
  fun undo(change: Change, undone: () -> Unit = {}, after: suspend () -> Unit = {}) {
    scope.launch {
      val failed = failure { takeBack(change) }
      if (failed == null) undone()
      tell(failed?.let { "Not undone: $it" } ?: "Undone", problem = failed != null)
      after()
    }
  }

  /** Says that something is [done] (or, for a [problem], how far it got), with "Undo" when it can be; [undone] runs when it was. */
  fun offer(done: String, change: Change, problem: Boolean = false, undone: () -> Unit = {}) {
    if (!change.canUndo) return tell(done, problem)
    host.currentSnackbarData?.dismiss()
    scope.launch {
      if (host.showMessage(done, problem, actionLabel = "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo(change, undone)
    }
  }

  /**
   * Makes a change to each of [targets], one after the other, and offers to undo them together. The first failure ends
   * it. [done] null: what was done is plain to see and isn't said. [undone] runs when it was all undone.
   */
  fun <T> each(targets: List<T>, done: String?, failed: String, undone: () -> Unit = {}, change: suspend (T) -> Change) {
    scope.launch {
      var all = Change(emptyList())
      try {
        targets.forEach { all += change(it) }
        if (done != null) offer(done, all, undone = undone)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // What was changed before the failure can still be undone.
        offer(if (e is Overtaken) reason(e) else "$failed: ${reason(e)}", all, problem = true)
      }
    }
  }
}
