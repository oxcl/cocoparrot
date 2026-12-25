package app.coco.calendar.ui

import app.coco.calendar.core.Draft
import app.coco.calendar.core.Event
import app.coco.calendar.core.Occurrence
import app.coco.calendar.core.Scope
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Remote
import app.coco.calendar.data.RowSet
import app.coco.calendar.data.Saved
import app.coco.calendar.event
import app.coco.calendar.own
import app.coco.calendar.rows
import app.coco.core.store.JdbcSqlDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** What the editor shows of a series, and what it saves when a sync changed the event while it was open. */
class EditorTest {
  private var ids = 0
  private val repo = CalendarRepository(JdbcSqlDb(LocalDb.SCHEMA), { 1_000L }) { "new${++ids}" }

  private val single = event("e", "2026-12-24T10:00", "2026-12-24T11:00")
  private val weekly = event("s", "2026-12-07T10:00", "2026-12-07T11:00", "FREQ=WEEKLY;BYDAY=MO")
  private val moved = event("r", "2026-12-15T12:00", "2026-12-15T13:00").copy(uid = "s", seriesId = "s", originalStart = "2026-12-14T10:00")

  @Before fun calendars() = receive(rows(listOf(own)))

  private fun receive(rows: RowSet, cursor: Long = 1) = runBlocking { repo.applySync(repo.dirty(0), Remote(rows, null, cursor)) }
  private fun sync(vararg events: Event) = receive(rows(events = events.map { it.copy(updatedAt = it.updatedAt + 10) }), 2)
  private fun save(id: String, edited: Event, opened: Event, scope: Scope = Scope.ALL, occurrence: String? = null) =
    (runBlocking { repo.updateEvent(id, edited, scope, occurrence, opened) } as Saved.Done).event!!

  @Test fun onlyWhatThePersonChangedIsSavedOverWhatASyncBrought() {
    receive(rows(events = listOf(single)))
    sync(single.copy(title = "renamed elsewhere", start = "2026-12-28T15:00", end = "2026-12-28T16:00"))
    val saved = save("e", single.copy(location = "Room 2"), opened = single)
    assertEquals("renamed elsewhere", saved.title)
    assertEquals("Room 2", saved.location)
    assertEquals("2026-12-28T15:00" to "2026-12-28T16:00", saved.start to saved.end)
  }

  @Test fun aNewEndDoesNotBringTheOldStartBack() {
    receive(rows(events = listOf(single)))
    sync(single.copy(start = "2026-12-28T15:00", end = "2026-12-28T16:00"))
    val saved = save("e", single.copy(end = "2026-12-24T11:30"), opened = single)
    assertEquals("2026-12-28T15:00" to "2026-12-28T16:30", saved.start to saved.end)
  }

  @Test fun oneOccurrenceOfASeriesThatASyncChanged() {
    receive(rows(events = listOf(weekly)))
    val opened = weekly.copy(start = "2026-12-14T10:00", end = "2026-12-14T11:00")
    sync(weekly.copy(title = "renamed", end = "2026-12-07T12:00"))
    val saved = save("s", opened.copy(notes = "bring cake"), opened, Scope.THIS, "2026-12-14T10:00")
    assertEquals("renamed", saved.title)
    assertEquals("bring cake", saved.notes)
    assertEquals("2026-12-14T10:00" to "2026-12-14T12:00", saved.start to saved.end)
  }

  @Test fun allOfASeriesThatASyncMoved() {
    receive(rows(events = listOf(weekly)))
    sync(weekly.copy(start = "2026-12-07T14:00", end = "2026-12-07T15:00"))
    // The occurrence is named by its start, which the sync moved: the editor's is gone.
    val refused = runBlocking { repo.updateEvent("s", weekly.copy(title = "x"), Scope.ALL, "2026-12-07T10:00", weekly) }
    assertEquals(true, refused is Saved.Refused)
    sync(weekly.copy(location = "Hall", updatedAt = 30))
    assertEquals("Hall", save("s", weekly.copy(title = "x"), weekly, Scope.ALL, "2026-12-07T10:00").location)
  }

  @Test fun theRuleOfAMovedOccurrenceIsTheSeries() {
    val series = weekly
    val target = Occurrence(moved, series, own, "2026-12-14T10:00", 0, 0, 0, 0)
    val opened = Draft.of(target)
    assertEquals("2026-12-07T10:00", ruleStart(opened, opened, target))
    assertEquals("Moved a day on in the editor", "2026-12-08T10:00", ruleStart(Draft.withStart(opened, "2026-12-16T12:00"), opened, target))
    assertEquals("Remove it", removeLabel(1))
    assertEquals("Remove them", removeLabel(2))
  }
}
