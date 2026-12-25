package app.coco.calendar.data

import app.coco.calendar.core.EventCalendar

/**
 * Asked for by the person: the server reads the Google, Outlook, birthday and pill calendars again, and the phone syncs.
 * Returns what went wrong, to show; null when all is up to date. A server that can't read them still syncs our own.
 */
suspend fun refreshAll(readAgain: suspend () -> List<EventCalendar>, sync: suspend () -> Unit): String? = try {
  val read = runCatching { readAgain() }
  sync()
  read.getOrThrow().filter { it.error != null }.takeIf { it.isNotEmpty() }?.let { failed -> "Couldn't read ${failed.joinToString { it.name }}. Settings says why." }
} catch (e: kotlinx.coroutines.CancellationException) {
  throw e
} catch (e: Exception) {
  "Couldn't refresh: ${e.message ?: "no connection"}"
}
