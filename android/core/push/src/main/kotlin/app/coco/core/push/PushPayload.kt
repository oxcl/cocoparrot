package app.coco.core.push

import app.coco.core.items.CocoItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** One push message, read (docs/SHARED.md §5). */
sealed interface PushMessage {
  /** `kind=item`: a new item to notify about. */
  data class Item(val item: CocoItem) : PushMessage

  /** `kind=sync`: something changed elsewhere (another phone, the web); refresh. */
  data class Sync(val app: String) : PushMessage

  /** `kind=notice`: a message for the person (mail's storage warning), shown as a plain notification. */
  data class Notice(val app: String, val notice: String, val message: String) : PushMessage

  /** A kind this build doesn't know yet. */
  data class Other(val kind: String, val data: Map<String, String>) : PushMessage
}

/** The push payload every Coco server sends: all values are strings, `data` is the JSON of [CocoItem.data]. */
object PushPayload {
  private val json = Json { ignoreUnknownKeys = true }

  /** Null when the message has no `kind`, or is an item without its ids. */
  fun parse(data: Map<String, String>): PushMessage? = when (val kind = data["kind"]) {
    null -> null
    "item" -> item(data)?.let(PushMessage::Item)
    "sync" -> PushMessage.Sync(data["app"].orEmpty())
    "notice" -> PushMessage.Notice(data["app"].orEmpty(), data["notice"].orEmpty(), data["message"].orEmpty())
    else -> PushMessage.Other(kind, data)
  }

  /**
   * The item of a `kind=item` message. `app`, `id` and `thread` are required; `title`, `who` and `snippet` are absent
   * when the user turned previews off.
   */
  fun item(d: Map<String, String>, now: Long = System.currentTimeMillis()): CocoItem? {
    val app = d["app"]?.takeIf { it.isNotEmpty() } ?: return null
    val id = d["id"]?.takeIf { it.isNotEmpty() } ?: return null
    val thread = d["thread"]?.takeIf { it.isNotEmpty() } ?: return null
    return CocoItem(
      app = app,
      id = id,
      container = d["container"].orEmpty(),
      containerName = d["containerName"].orEmpty(),
      thread = thread,
      date = d["date"]?.toLongOrNull() ?: now,
      title = d["title"].orEmpty(),
      who = d["who"].orEmpty(),
      snippet = d["snippet"].orEmpty(),
      unread = d["unread"].let { it == "true" || it == "1" },
      data = d["data"]?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: JsonObject(emptyMap()),
    )
  }
}
