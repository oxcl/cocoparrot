package app.coco.core.store

import android.content.Context
import app.coco.core.items.CocoItem
import app.coco.core.items.CocoQuery
import app.coco.core.items.ItemText
import app.coco.core.items.matchesIn
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The full text of an item once it was loaded, plus the app's own rendering of it ([content], e.g. mail's HTML message JSON). */
data class ItemBody(val text: String, val content: String? = null)

/** A search hit from the store with the folded text it was matched on (core:search re-checks edited queries on it). */
data class StoredHit(val item: CocoItem, val text: String)

/**
 * The on-device cache of every Coco app (docs/SHARED.md §4): lazy but greedy. Nothing is downloaded just to fill it,
 * but everything an app loads is kept (list pages, threads, full bodies, search hits) in one SQLite database per app
 * process, with an FTS4 index over the folded text ([ItemText.haystack]), so lists, threads, Peek and search work
 * offline and draw before the network answers.
 *
 * - items: one row per [CocoItem] (key app + id), with the full body once loaded.
 * - lists: the last known order of a list (a view, a folder, a conversation list).
 * - values: small JSON documents an app wants back offline (a thread's header, a list's paging state, the sidebar).
 *
 * Eviction is by size only: past [maxItems] items, the least recently touched go (reads by id, thread or list touch).
 * Every call blocks: use it from a worker thread.
 */
class CocoStore(
  private val db: SqlDb,
  private val maxItems: Int = DEFAULT_MAX_ITEMS,
  private val now: () -> Long = System::currentTimeMillis,
) {
  // ---------------------------------------------------------------- items

  /** Stores or updates the envelopes of [items]. A body already loaded is kept. */
  fun put(items: List<CocoItem>) {
    if (items.isEmpty()) return
    db.transaction {
      val t = now()
      items.forEach { upsert(it, null, t) }
      evictIfNeeded()
    }
  }

  /** Stores [item] together with its full [body] (and optional app [content]). */
  fun put(item: CocoItem, body: ItemBody) {
    db.transaction {
      upsert(item, body, now())
      evictIfNeeded()
    }
  }

  /** Sets the full body of an item already stored; false if the item isn't (store its envelope first). */
  fun putBody(app: String, id: String, body: ItemBody): Boolean = db.transaction {
    val item = get(app, id, touch = false) ?: return@transaction false
    upsert(item, body, now())
    true
  }

  fun get(app: String, id: String): CocoItem? = get(app, id, touch = true)

  /** The full body, or null if it was never loaded. */
  fun body(app: String, id: String): ItemBody? =
    db.query("SELECT body, content FROM items WHERE app = ? AND id = ? AND body IS NOT NULL", app, id) { r -> ItemBody(r.string(0)!!, r.string(1)) }
      .firstOrNull()

  /** The cached items of [thread], oldest first, optionally only from [since] on. */
  fun thread(app: String, thread: String, since: Long = Long.MIN_VALUE): List<CocoItem> {
    val items = db.query("SELECT $COLUMNS FROM items i WHERE app = ? AND thread = ? AND date >= $since ORDER BY date ASC, id ASC", app, thread, row = ::item)
    touch(app, items.map { it.id })
    return items
  }

  /**
   * A fresh copy of the newest part of [thread], from [since] on: [items] are stored and cached items of that window
   * that are no longer in it (deleted, moved away) are dropped. Older cached items stay.
   */
  fun replaceThread(app: String, thread: String, items: List<CocoItem>, since: Long) {
    db.transaction {
      val keep = items.map { it.id }.toSet()
      val gone = db.query("SELECT id FROM items WHERE app = ? AND thread = ? AND date >= $since", app, thread) { it.string(0)!! }.filter { it !in keep }
      remove(app, gone)
      put(items)
    }
  }

  /** Marks items read or unread (an action taken here, before the network confirms it). */
  fun setUnread(app: String, ids: Collection<String>, unread: Boolean) {
    if (ids.isEmpty()) return
    db.transaction { ids.forEach { db.exec("UPDATE items SET unread = ? WHERE app = ? AND id = ?", if (unread) 1L else 0L, app, it) } }
  }

  /** Forgets items (deleted, moved to spam): from every list too. */
  fun remove(app: String, ids: Collection<String>) {
    if (ids.isEmpty()) return
    db.transaction {
      for (id in ids) {
        db.exec("DELETE FROM items_fts WHERE docid IN (SELECT row FROM items WHERE app = ? AND id = ?)", app, id)
        db.exec("DELETE FROM items WHERE app = ? AND id = ?", app, id)
        db.exec("DELETE FROM lists WHERE app = ? AND id = ?", app, id)
      }
    }
  }

  // ---------------------------------------------------------------- search

  /**
   * Cached items of [app] matching [query], newest first: FTS4 finds the candidates (every word of a term as a prefix),
   * then [CocoQuery.matches] checks each exactly on its folded text (terms as substrings and every filter). With
   * [container], only that line's or account's items (all of them for an empty query). A query without words to look
   * up (only filters) scans the newest [SCAN_LIMIT] items the dates and the container leave.
   */
  fun search(app: String, query: CocoQuery, limit: Int = 200, container: String? = null): List<StoredHit> {
    if (query.isEmpty && container == null) return emptyList()
    val match = ftsQuery(query.terms)
    val (from, until) = query.dateRange(ZoneId.systemDefault())
    val narrow = buildString {
      if (query.unread) append(" AND i.unread = 1")
      if (from != null) append(" AND i.date >= $from")
      if (until != null) append(" AND i.date < $until")
      if (container != null) append(" AND i.container = ?")
    }
    val inContainer = listOfNotNull(container).toTypedArray()
    val rows = if (match != null) {
      db.query(
        "SELECT $COLUMNS, f.text FROM items_fts f JOIN items i ON i.row = f.docid WHERE f.text MATCH ? AND i.app = ?$narrow ORDER BY i.date DESC LIMIT ${limit * 4 + 50}",
        match, app, *inContainer,
      ) { r -> StoredHit(item(r), r.string(COLUMN_COUNT).orEmpty()) }
    } else {
      db.query(
        "SELECT $COLUMNS, f.text FROM items i LEFT JOIN items_fts f ON f.docid = i.row WHERE i.app = ?$narrow ORDER BY i.date DESC LIMIT $SCAN_LIMIT",
        app, *inContainer,
      ) { r -> StoredHit(item(r), r.string(COLUMN_COUNT).orEmpty()) }
    }
    return rows.asSequence().filter { query.matchesIn(container, it.item, it.text) }.take(limit).toList()
  }

  /** Who wrote to the person, as written on the items of [app], the most recent first: suggestions for a contact filter. */
  fun senders(app: String, limit: Int = 3000): List<String> =
    db.query("SELECT who FROM items WHERE app = ? AND from_me = 0 AND who != '' GROUP BY who ORDER BY MAX(date) DESC LIMIT $limit", app) { it.string(0)!! }

  // ---------------------------------------------------------------- lists

  /**
   * Stores one page of a list: page 1 ([append] = false) replaces the list, later pages are appended (items already in
   * the list keep their place).
   */
  fun putList(app: String, listKey: String, items: List<CocoItem>, append: Boolean) {
    db.transaction {
      put(items)
      if (!append) db.exec("DELETE FROM lists WHERE app = ? AND list_key = ?", app, listKey)
      val present = if (append) db.query("SELECT id FROM lists WHERE app = ? AND list_key = ?", app, listKey) { it.string(0)!! }.toMutableSet() else mutableSetOf()
      var position = db.query("SELECT COALESCE(MAX(position), -1) FROM lists WHERE app = ? AND list_key = ?", app, listKey) { it.long(0) }.first()
      for (item in items) {
        if (!present.add(item.id)) continue
        db.exec("INSERT INTO lists(app, list_key, position, id) VALUES (?, ?, ?, ?)", app, listKey, ++position, item.id)
      }
    }
  }

  /** The list as last seen (at most [limit] items), in its order; empty if never loaded. */
  fun list(app: String, listKey: String, limit: Int = 1000): List<CocoItem> {
    val items = db.query(
      "SELECT $COLUMNS FROM lists l JOIN items i ON i.app = l.app AND i.id = l.id WHERE l.app = ? AND l.list_key = ? ORDER BY l.position LIMIT $limit",
      app, listKey, row = ::item,
    )
    touch(app, items.map { it.id })
    return items
  }

  /** Takes items out of one list (archived out of the inbox) without forgetting them. */
  fun removeFromList(app: String, listKey: String, ids: Collection<String>) {
    if (ids.isEmpty()) return
    db.transaction { ids.forEach { db.exec("DELETE FROM lists WHERE app = ? AND list_key = ? AND id = ?", app, listKey, it) } }
  }

  // ---------------------------------------------------------------- values

  fun putValue(app: String, key: String, value: String) {
    db.transaction {
      db.exec("DELETE FROM kv WHERE app = ? AND key = ?", app, key)
      db.exec("INSERT INTO kv(app, key, value, touched_at) VALUES (?, ?, ?, ?)", app, key, value, now())
    }
  }

  fun value(app: String, key: String): String? = db.query("SELECT value FROM kv WHERE app = ? AND key = ?", app, key) { it.string(0) }.firstOrNull()

  fun removeValue(app: String, key: String) = db.exec("DELETE FROM kv WHERE app = ? AND key = ?", app, key)

  // ---------------------------------------------------------------- housekeeping

  /** Forgets everything of every app (sign-out). */
  fun clear() {
    db.transaction { listOf("items_fts", "items", "lists", "kv").forEach { db.exec("DELETE FROM $it") } }
  }

  fun count(app: String): Int = db.query("SELECT COUNT(*) FROM items WHERE app = ?", app) { it.long(0).toInt() }.first()

  // ---------------------------------------------------------------- internals

  private fun get(app: String, id: String, touch: Boolean): CocoItem? {
    val item = db.query("SELECT $COLUMNS FROM items i WHERE app = ? AND id = ?", app, id, row = ::item).firstOrNull()
    if (item != null && touch) touch(app, listOf(id))
    return item
  }

  private fun upsert(item: CocoItem, body: ItemBody?, t: Long) {
    val existing = db.query("SELECT row, body FROM items WHERE app = ? AND id = ?", item.app, item.id) { it.long(0) to it.string(1) }.firstOrNull()
    val data = item.data.toString()
    val unread = if (item.unread) 1L else 0L
    val fromMe = if (item.fromMe) 1L else 0L
    if (existing == null) {
      db.exec(
        "INSERT INTO items(app, id, container, container_name, thread, date, title, who, snippet, body, content, unread, from_me, data, touched_at) " +
          "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        item.app, item.id, item.container, item.containerName, item.thread, item.date, item.title, item.who, item.snippet,
        body?.text, body?.content, unread, fromMe, data, t,
      )
    } else if (body == null) {
      db.exec(
        "UPDATE items SET container = ?, container_name = ?, thread = ?, date = ?, title = ?, who = ?, snippet = ?, unread = ?, from_me = ?, data = ?, touched_at = ? WHERE row = ?",
        item.container, item.containerName, item.thread, item.date, item.title, item.who, item.snippet, unread, fromMe, data, t, existing.first,
      )
    } else {
      db.exec(
        "UPDATE items SET container = ?, container_name = ?, thread = ?, date = ?, title = ?, who = ?, snippet = ?, body = ?, content = ?, unread = ?, from_me = ?, data = ?, touched_at = ? WHERE row = ?",
        item.container, item.containerName, item.thread, item.date, item.title, item.who, item.snippet, body.text, body.content, unread, fromMe, data, t, existing.first,
      )
    }
    val row = existing?.first ?: db.query("SELECT row FROM items WHERE app = ? AND id = ?", item.app, item.id) { it.long(0) }.first()
    db.exec("DELETE FROM items_fts WHERE docid = ?", row)
    db.exec("INSERT INTO items_fts(docid, text) VALUES (?, ?)", row, ItemText.haystack(item, body?.text ?: existing?.second))
  }

  private fun touch(app: String, ids: List<String>) {
    if (ids.isEmpty()) return
    val t = now()
    db.transaction { ids.forEach { db.exec("UPDATE items SET touched_at = ? WHERE app = ? AND id = ?", t, app, it) } }
  }

  private fun evictIfNeeded() {
    val total = db.query("SELECT COUNT(*) FROM items") { it.long(0) }.first()
    if (total <= maxItems) return
    // Down to 90% at once, so a full cache doesn't evict on every write.
    val drop = total - maxItems * 9L / 10
    val oldest = "SELECT row FROM items ORDER BY touched_at ASC, date ASC LIMIT $drop"
    db.exec("DELETE FROM items_fts WHERE docid IN ($oldest)")
    db.exec("DELETE FROM items WHERE row IN ($oldest)")
    db.exec("DELETE FROM lists WHERE NOT EXISTS (SELECT 1 FROM items i WHERE i.app = lists.app AND i.id = lists.id)")
  }

  private fun item(r: SqlRow) = CocoItem(
    app = r.string(0)!!,
    id = r.string(1)!!,
    container = r.string(2).orEmpty(),
    containerName = r.string(3).orEmpty(),
    thread = r.string(4).orEmpty(),
    date = r.long(5),
    title = r.string(6).orEmpty(),
    who = r.string(7).orEmpty(),
    snippet = r.string(8).orEmpty(),
    unread = r.long(9) != 0L,
    fromMe = r.long(10) != 0L,
    data = r.string(11)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: JsonObject(emptyMap()),
  )

  companion object {
    const val DEFAULT_MAX_ITEMS = 50_000
    /** How many of the newest items a query without words to look up (only filters) checks. */
    const val SCAN_LIMIT = 5_000
    const val VERSION = 1
    const val FILE = "coco-store.db"

    private const val COLUMNS = "i.app, i.id, i.container, i.container_name, i.thread, i.date, i.title, i.who, i.snippet, i.unread, i.from_me, i.data"
    private const val COLUMN_COUNT = 12

    val SCHEMA = listOf(
      """CREATE TABLE items(
        row INTEGER PRIMARY KEY,
        app TEXT NOT NULL, id TEXT NOT NULL,
        container TEXT NOT NULL, container_name TEXT NOT NULL, thread TEXT NOT NULL, date INTEGER NOT NULL,
        title TEXT NOT NULL, who TEXT NOT NULL, snippet TEXT NOT NULL,
        body TEXT, content TEXT,
        unread INTEGER NOT NULL, from_me INTEGER NOT NULL, data TEXT NOT NULL,
        touched_at INTEGER NOT NULL,
        UNIQUE(app, id))""",
      "CREATE INDEX items_thread ON items(app, thread, date)",
      "CREATE INDEX items_date ON items(app, date)",
      "CREATE INDEX items_touched ON items(touched_at)",
      // docid = items.row; the text is ItemText.haystack (already folded). prefix= makes short prefix queries fast.
      "CREATE VIRTUAL TABLE items_fts USING fts4(text, prefix=\"2,3\")",
      "CREATE TABLE lists(app TEXT NOT NULL, list_key TEXT NOT NULL, position INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY(app, list_key, position))",
      "CREATE INDEX lists_id ON lists(app, id)",
      "CREATE TABLE kv(app TEXT NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, touched_at INTEGER NOT NULL, PRIMARY KEY(app, key))",
    )

    @Volatile private var instance: CocoStore? = null

    /** The process's store (one database file per app). */
    fun get(context: Context): CocoStore = instance ?: synchronized(this) {
      instance ?: CocoStore(AndroidSqlDb(context, FILE, VERSION, SCHEMA)).also { instance = it }
    }

    /**
     * The FTS4 query for [terms] (already folded): each term's words, as the simple tokenizer splits them (on ASCII
     * characters that aren't letters or digits), the last one a prefix; a term of several words is a phrase. Terms FTS
     * can't narrow are left to the exact check: digits only (a phone number matches anywhere inside, "1234567" in
     * "5551234567") and terms without a word. Null when no term is left: then the newest items are scanned.
     */
    fun ftsQuery(terms: List<String>): String? {
      val parts = terms.mapNotNull { term ->
        if (term.all { it.isDigit() }) return@mapNotNull null
        val words = term.split(separators).filter { it.isNotEmpty() }
        when (words.size) {
          0 -> null
          1 -> "${words[0]}*"
          else -> "\"${words.joinToString(" ")}*\""
        }
      }
      return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private val separators = Regex("[\\x00-\\x2F\\x3A-\\x40\\x5B-\\x60\\x7B-\\x7F]+")
  }
}
