package app.coco.pills.data

import android.content.Context
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb

/**
 * The person's pills. Without an account this is the only copy there is, so it is never started over: a new [VERSION]
 * comes with its statements in [UPGRADES].
 */
object LocalDb {
  const val VERSION = 1

  /** `UPGRADES[2]`: from version 1 to 2. */
  val UPGRADES = emptyMap<Int, List<String>>()

  val SCHEMA = listOf(
    // A pill as JSON (the API's shape); `deleted` rows are tombstones waiting to be synced.
    "CREATE TABLE pills (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE doses (pill_id TEXT NOT NULL, due_at INTEGER NOT NULL, status TEXT NOT NULL, at INTEGER NOT NULL, amount REAL NOT NULL, updated_at INTEGER NOT NULL, dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (pill_id, due_at))",
    "CREATE TABLE stock (id TEXT PRIMARY KEY, pill_id TEXT NOT NULL, kind TEXT NOT NULL, delta REAL NOT NULL, at INTEGER NOT NULL, note TEXT NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
  )

  fun open(context: Context): SqlDb = AndroidSqlDb(context, "pills.db", VERSION, SCHEMA, UPGRADES)
}
