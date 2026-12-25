package app.coco.core.store

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One result row: columns by index, as in the SELECT. */
interface SqlRow {
  fun string(i: Int): String?
  fun long(i: Int): Long
}

/**
 * The little of SQLite that [CocoStore] needs. On the phone it is Android's own SQLite ([AndroidSqlDb]); JVM tests run
 * the same SQL on a real SQLite through JDBC. Blocking: call from a worker thread.
 */
interface SqlDb {
  /** A statement without results; [args] are bound in order (String, Long, Int, null). */
  fun exec(sql: String, vararg args: Any?)

  /** Rows of a SELECT. [args] are bound as text, so compare them only with typed columns (or inline numbers). */
  fun <T> query(sql: String, vararg args: String, row: (SqlRow) -> T): List<T>

  /** Runs [block] in one transaction (nested calls join the outer one). */
  fun <T> transaction(block: () -> T): T
}

/**
 * Android's SQLite (with FTS4, always compiled in), in WAL mode. Without [upgrades] it is a cache: a new [version] starts
 * it over. With them it is the person's data and is never dropped: `upgrades[3]` are the statements from version 2 to 3.
 */
class AndroidSqlDb(
  context: Context,
  name: String,
  version: Int,
  private val schema: List<String>,
  private val upgrades: Map<Int, List<String>>? = null,
) : SqlDb {
  private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, version) {
    override fun onCreate(db: SQLiteDatabase) = schema.forEach(db::execSQL)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
      if (upgrades == null) return recreate(db)
      for (to in oldVersion + 1..newVersion) {
        (upgrades[to] ?: error("$name has no upgrade to version $to")).forEach(db::execSQL)
      }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
      if (upgrades == null) recreate(db) else super.onDowngrade(db, oldVersion, newVersion)

    private fun recreate(db: SQLiteDatabase) {
      val names = db.rawQuery("SELECT type, name FROM sqlite_master WHERE type IN ('table', 'view') AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'", null)
        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
      // Virtual tables first: dropping one also drops its shadow tables.
      names.sortedBy { if (it.first == "table") 0 else 1 }.forEach { (_, n) -> db.execSQL("DROP TABLE IF EXISTS \"$n\"") }
      onCreate(db)
    }
  }.apply { setWriteAheadLoggingEnabled(true) }

  private val db get() = helper.writableDatabase

  override fun exec(sql: String, vararg args: Any?) {
    if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args)
  }

  override fun <T> query(sql: String, vararg args: String, row: (SqlRow) -> T): List<T> =
    db.rawQuery(sql, arrayOf(*args)).use { c ->
      val r = CursorRow(c)
      buildList { while (c.moveToNext()) add(row(r)) }
    }

  override fun <T> transaction(block: () -> T): T {
    val d = db
    d.beginTransaction()
    try {
      val result = block()
      d.setTransactionSuccessful()
      return result
    } finally {
      d.endTransaction()
    }
  }

  private class CursorRow(private val c: Cursor) : SqlRow {
    override fun string(i: Int): String? = if (c.isNull(i)) null else c.getString(i)
    override fun long(i: Int): Long = c.getLong(i)
  }
}
