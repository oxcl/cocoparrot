package app.coco.core.items

import android.content.Context
import android.content.Intent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What an app does for the item actions (docs/SHARED.md §5). The shared engine (core:push `CocoActions`, used by
 * notification buttons and Peek) does everything else: clipboard, share sheet, starting activities, clearing or
 * re-posting the notification.
 */
interface ItemActions {
  /**
   * The server (or local) part of [action] on [item]: only [ItemAction.Reply] (with [text]), [ItemAction.MarkRead],
   * [ItemAction.Archive], [ItemAction.Spam] and [ItemAction.Delete] arrive here. Runs off the main thread; throws when
   * it failed (the notification, gone since the tap, then comes back saying so).
   */
  suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String? = null)

  /** Where tapping the notification and Peek's Open go. */
  fun openIntent(context: Context, item: CocoItem): Intent
}

/** [CocoItem] as one JSON string: how an item travels in intent extras (notification buttons, Peek). */
object ItemJson {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  fun encode(item: CocoItem): String = json.encodeToString(CocoItem.serializer(), item)

  fun decode(s: String?): CocoItem? = s?.let { runCatching { json.decodeFromString(CocoItem.serializer(), it) }.getOrNull() }
}

/** The text a one-time code or a share is taken from: title and snippet. */
val CocoItem.text: String get() = listOf(title, snippet).filter { it.isNotBlank() }.joinToString("\n")

/** [CocoItem.who] for display: the name of `"Name" <address>`, else the address as written. */
val CocoItem.whoName: String
  get() {
    val w = who.trim()
    val i = w.indexOf('<')
    return (if (i > 0) w.substring(0, i).trim().trim('"') else w.trim('<', '>')).ifEmpty { w }
  }

/** A string field of [CocoItem.data] (a number is given as its digits), or null. */
fun CocoItem.dataString(key: String): String? = (data[key] as? JsonPrimitive)?.contentOrNull

/** A number field of [CocoItem.data] (sent as a number or as a numeric string), or null. */
fun CocoItem.dataLong(key: String): Long? = (data[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.content.toLongOrNull() }

fun CocoItem.dataInt(key: String): Int? = (data[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.content.toIntOrNull() }
