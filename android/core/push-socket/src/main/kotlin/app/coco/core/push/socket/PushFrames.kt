package app.coco.core.push.socket

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.serialization.Serializable

/** One message of the push socket: [data] is what FCM would carry (docs/SHARED.md §5). */
@Serializable
data class PushFrame(val id: String, val data: Map<String, String>) {
  companion object {
    /** Null for anything that isn't a message ("pong", something newer than this build). */
    fun parse(text: String): PushFrame? =
      if (!text.startsWith("{")) null else runCatching { CocoJson.decodeFromString(serializer(), text) }.getOrNull()
  }
}

@Serializable
private data class Ack(val ack: String)

fun ackText(id: String): String = CocoJson.encodeToString(Ack.serializer(), Ack(id))

/**
 * The ids of the messages handled last, kept across starts: the server sends a message again when its ack got lost.
 * More than the server keeps for one phone (200), so nothing it can still send is forgotten.
 */
class SeenIds(private val kv: KeyValueStore, private val max: Int = 300) {
  private val ids = LinkedHashSet(
    kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty(),
  )

  operator fun contains(id: String) = id in ids

  fun add(id: String) {
    ids += id
    while (ids.size > max) ids.remove(ids.first())
    kv.edit(commit = true) { putString(KEY, CocoJson.encodeToString(ids.toList())) }
  }

  companion object {
    const val KEY = "socketSeen"
  }
}
