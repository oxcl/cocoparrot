package app.coco.core.items

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The one envelope every shared engine passes around: search hits, cached rows, push payloads, notifications and Peek
 * (docs/SHARED.md §1). [data] carries the app's own fields.
 */
@Serializable
data class CocoItem(
  val app: String,
  val id: String,
  val container: String,
  val containerName: String = "",
  val thread: String,
  val date: Long,
  val title: String = "",
  val who: String = "",
  val snippet: String = "",
  val unread: Boolean = false,
  val fromMe: Boolean = false,
  val data: JsonObject = JsonObject(emptyMap()),
) {
  /** Unique across apps: what search de-duplicates on and the cache keys by. */
  val key: String get() = "$app/$id"
}

/** Answer of `GET <base>/search` (docs/SHARED.md §3). */
@Serializable
data class SearchResponse(val q: String = "", val tier: String = "", val items: List<CocoItem> = emptyList(), val next: String? = null)

/** The one action vocabulary of notifications, Peek and lists (docs/SHARED.md §5). */
enum class ItemAction { Reply, MarkRead, Archive, Spam, Delete, CopyCode, Share, Open, Peek }
