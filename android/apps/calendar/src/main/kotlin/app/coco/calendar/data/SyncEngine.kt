package app.coco.calendar.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement

/**
 * Syncs the phone's data with the server in both directions (docs/calendar/API.md "Sync"). One at a time. [account]
 * is who is signed in, on which server; null when nobody is. [onBadRow] hears of a row of the server's that can't be read:
 * it is left out, so it doesn't stop the others.
 */
class SyncEngine(
  private val repo: CalendarRepository,
  private val account: () -> String?,
  private val onBadRow: (Exception) -> Unit = {},
  private val api: () -> CalendarApi,
) {
  private val mutex = Mutex()

  /**
   * Sends what changed here and takes what changed elsewhere, until both are done. Throws when the server can't be reached.
   * Does nothing without an account, and while the data here is another's: the person is asked first.
   */
  suspend fun sync(): Unit = mutex.withLock {
    if (!repo.claim(account() ?: return)) return
    if (repo.mustJoin()) {
      exchange(send = false)
      repo.join()
    }
    repo.weekStartToSend()?.let {
      api().saveWeekStart(it)
      repo.weekStartSent(it)
    }
    exchange(send = true)
  }

  /** The person signed out, or in to another account: the data stays as nobody's, or goes. No sync is under way meanwhile. */
  suspend fun leave(keep: Boolean) = mutex.withLock { if (keep) repo.release() else repo.clear() }

  private suspend fun exchange(send: Boolean) {
    var rounds = 0
    var fromStart = false
    while (rounds++ < MAX_ROUNDS) {
      val dirty = repo.dirty(if (send) BATCH else 0)
      val answer = api().sync(
        SyncBody(
          cursor = if (fromStart) 0 else repo.cursor(),
          calendars = dirty.rows.calendars.map(Rows.Calendars::toJson),
          events = dirty.rows.events.map(Rows.Events::toJson),
          alerts = dirty.rows.alerts.map(Rows.Alerts::toJson),
          marks = dirty.rows.marks.map(Rows.Marks::toJson),
        ),
      )
      val rows = RowSet(read(Rows.Calendars, answer.calendars), read(Rows.Events, answer.events), read(Rows.Alerts, answer.alerts), read(Rows.Marks, answer.marks))
      repo.applySync(dirty, Remote(rows, answer.settings, answer.cursor, answer.rejected))
      // A calendar that could not be deleted comes back, but its events are gone here: read everything again.
      fromStart = dirty.rows.calendars.any { c -> c is Change.Delete && answer.rejected.any { it.id == c.id } }
      if (!answer.more && !fromStart && dirty.size < BATCH) break
    }
  }

  private fun <T> read(rows: Rows<T>, json: List<JsonElement>): List<Change<T>> = json.mapNotNull {
    try {
      rows.fromJson(it)
    } catch (e: IllegalArgumentException) { // SerializationException is one
      onBadRow(e)
      null
    } catch (e: NoSuchElementException) {
      onBadRow(e)
      null
    }
  }

  companion object {
    /** The server takes at most 500 changes at a time. */
    const val BATCH = 200

    /** A first sync of many calendars takes many pages. */
    private const val MAX_ROUNDS = 200
  }
}
