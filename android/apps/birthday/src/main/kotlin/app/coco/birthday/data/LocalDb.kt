package app.coco.birthday.data

import android.content.Context
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb

/** The people on this phone, often the only copy there is: a new [VERSION] needs its statements in `upgrades`. */
object LocalDb {
  const val VERSION = 1

  val SCHEMA = listOf(
    // `json` is a PersonDto. `dirty`: not sent yet. `known`: the server had them. A deleted one stays until that is sent.
    "CREATE TABLE people (id TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL, dirty INTEGER NOT NULL, known INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0)",
  )

  fun open(context: Context): SqlDb = AndroidSqlDb(context, "birthday.db", VERSION, SCHEMA, upgrades = emptyMap())
}
