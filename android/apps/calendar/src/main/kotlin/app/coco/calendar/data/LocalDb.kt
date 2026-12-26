package app.coco.calendar.data

import android.content.Context
import app.coco.core.alarm.SqlAlarmStates
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb

/**
 * Everything the person has here: the views and the alarms work from it, so the app needs no internet and no account.
 * Without an account it is the only copy, so a new [VERSION] always comes with its upgrade.
 */
object LocalDb {
  const val VERSION = 2

  private const val MARKS = "CREATE TABLE event_marks (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, alerts_since INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)"

  // Rows are JSON in the API's shape. `deleted` rows are tombstones waiting to be synced; `alerts_since` is
  // Snapshot.alertsSince.
  val SCHEMA = listOf(
    "CREATE TABLE calendars (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, alerts_since INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE events (id TEXT PRIMARY KEY, calendar_id TEXT NOT NULL, series_id TEXT, json TEXT NOT NULL, updated_at INTEGER NOT NULL, alerts_since INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE INDEX events_calendar ON events (calendar_id)",
    "CREATE INDEX events_dirty ON events (dirty) WHERE dirty = 1",
    "CREATE TABLE event_alerts (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, alerts_since INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    MARKS,
    // What this phone has done about an alert. Never synced.
    SqlAlarmStates.TABLE,
    "CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
  )

  val UPGRADES = mapOf(2 to listOf(MARKS))

  fun open(context: Context): SqlDb = AndroidSqlDb(context, "calendar.db", VERSION, SCHEMA, UPGRADES)
}
