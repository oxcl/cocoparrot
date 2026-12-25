package app.coco.mail

import app.coco.core.network.CocoJson
import app.coco.core.network.liveTextFrames
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Parses a /ws text frame; null for pong or anything unknown. */
fun parseLive(text: String): LiveEvent? {
  if (text == "pong") return null
  return runCatching {
    val o = CocoJson.parseToJsonElement(text).jsonObject
    when (o["type"]?.jsonPrimitive?.content) {
      "mailbox" -> LiveEvent.Mailbox(o["accountId"]?.jsonPrimitive?.int ?: 0)
      "accounts" -> LiveEvent.Accounts
      "drafts" -> LiveEvent.Drafts
      else -> null
    }
  }.getOrNull()
}

/**
 * Live mailbox events over `/ws` (bearer-authenticated like every call), on the shared reconnecting socket
 * (core:network: ping every 30 s, backoff 1 s … 30 s). Cancel the collector to disconnect.
 */
fun liveEvents(api: MailApi, onState: (Boolean) -> Unit = {}): Flow<LiveEvent> =
  api.http.liveTextFrames(url = { api.serverUrl().trimEnd('/') + "/ws" }, onState = onState).mapNotNull(::parseLive)
