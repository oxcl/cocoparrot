package app.coco.core.store

import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/** [SqlDb] on a real in-memory SQLite (sqlite-jdbc, FTS4 compiled in): the store's SQL tested on the JVM. */
class JdbcSqlDb(schema: List<String> = CocoStore.SCHEMA) : SqlDb, AutoCloseable {
  private val conn: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")
  private var depth = 0

  init {
    conn.createStatement().use { s -> schema.forEach { s.execute(it) } }
  }

  override fun exec(sql: String, vararg args: Any?) {
    conn.prepareStatement(sql).use { st ->
      args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
      st.execute()
    }
  }

  override fun <T> query(sql: String, vararg args: String, row: (SqlRow) -> T): List<T> =
    conn.prepareStatement(sql).use { st ->
      args.forEachIndexed { i, a -> st.setString(i + 1, a) }
      st.executeQuery().use { rs ->
        val r = RsRow(rs)
        buildList { while (rs.next()) add(row(r)) }
      }
    }

  override fun <T> transaction(block: () -> T): T {
    if (depth == 0) conn.autoCommit = false
    depth++
    var ok = false
    try {
      return block().also { ok = true }
    } finally {
      depth--
      if (depth == 0) {
        if (ok) conn.commit() else conn.rollback()
        conn.autoCommit = true
      }
    }
  }

  override fun close() = conn.close()

  private class RsRow(private val rs: ResultSet) : SqlRow {
    override fun string(i: Int): String? = rs.getString(i + 1)
    override fun long(i: Int): Long = rs.getLong(i + 1)
  }
}
