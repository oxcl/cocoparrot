package app.coco.pills.data

import android.content.Context
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb

/**
 * The phone's own copy of everything: it is what the reminders are worked out from, so the app works with no internet. A
 * new [VERSION] starts it empty (and the next sync fills it from the server; changes not yet synced are lost).
 */
object LocalDb {
  const val VERSION = 1

  val SCHEMA = listOf(
    // A pill as JSON (the API's shape); `deleted` rows are tombstones waiting to be synced.
    "CREATE TABLE pills (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE doses (pill_id TEXT NOT NULL, due_at INTEGER NOT NULL, status TEXT NOT NULL, at INTEGER NOT NULL, amount REAL NOT NULL, updated_at INTEGER NOT NULL, dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (pill_id, due_at))",
    "CREATE TABLE stock (id TEXT PRIMARY KEY, pill_id TEXT NOT NULL, kind TEXT NOT NULL, delta REAL NOT NULL, at INTEGER NOT NULL, note TEXT NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
  )

  fun open(context: Context): SqlDb = AndroidSqlDb(context, "pills.db", VERSION, SCHEMA)
}
