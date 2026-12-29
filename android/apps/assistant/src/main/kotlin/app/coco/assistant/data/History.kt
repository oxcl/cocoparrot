package app.coco.assistant.data

import android.content.Context
import app.coco.assistant.voice.Line
import app.coco.core.network.CocoJson
import app.coco.core.store.AndroidSqlDb
import app.coco.core.store.SqlDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A conversation by voice, [began] then (ms). */
data class Conversation(val id: String, val began: Long, val lines: List<SavedLine>) {
  val title: String get() = lines.firstOrNull { it.mine && !it.stranger }?.said ?: lines.first().said
}

/** A [Line] as it is kept. */
@Serializable
data class SavedLine(val mine: Boolean, val said: String, val heard: String? = null, val stranger: Boolean = false)

/** What was said, kept on this phone alone. */
class History(private val db: SqlDb, private val scope: CoroutineScope) {
  private val _all = MutableStateFlow<List<Conversation>?>(null)

  /** Newest first; null until they are read. */
  val all: StateFlow<List<Conversation>?> = _all

  /** One after the other. */
  private val writer = Dispatchers.IO.limitedParallelism(1)

  init {
    scope.launch(writer) { read() }
  }

  /** Writes a conversation as it is now; one without a word isn't one. */
  fun keep(id: String, began: Long, lines: List<Line>) {
    val saved = lines.filter { it.said.isNotBlank() }.map { SavedLine(it.mine, it.said, it.heard, it.stranger) }
    if (saved.none { it.mine }) return
    scope.launch(writer) {
      db.exec("INSERT OR REPLACE INTO conversations (id, began, lines) VALUES (?, ?, ?)", id, began, CocoJson.encodeToString(saved))
      read()
    }
  }

  fun delete(ids: Collection<String>) {
    scope.launch(writer) {
      db.transaction { ids.forEach { db.exec("DELETE FROM conversations WHERE id = ?", it) } }
      read()
    }
  }

  private fun read() {
    _all.value = db.query("SELECT id, began, lines FROM conversations ORDER BY began DESC") {
      Conversation(it.string(0)!!, it.long(1), CocoJson.decodeFromString(it.string(2)!!))
    }
  }

  companion object {
    /** The only copy there is: a new version needs its statements in `upgrades`. */
    private const val VERSION = 1
    val SCHEMA = listOf("CREATE TABLE conversations (id TEXT PRIMARY KEY, began INTEGER NOT NULL, lines TEXT NOT NULL)")

    fun open(context: Context): SqlDb = AndroidSqlDb(context, "assistant.db", VERSION, SCHEMA, upgrades = emptyMap())
  }
}
