package app.coco.core.cloud

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import kotlinx.serialization.Serializable

/** What the apps use AI for. Who does it is chosen in Coco Cloud, once for all of them. */
enum class AiPart { Text, Voice, Search, Decide, Live }

/** What every app may know of the server (workers/coco, `GET /info`). Signed in it also has what comes after [oldest]. */
@Serializable
data class ServerInfo(
  /** Its version. */
  val server: Long = 0,
  /** The oldest version of each app it speaks with. */
  val oldest: Map<String, Long> = emptyMap(),
  /** Where Coco Cloud is on it. */
  val cloud: String? = null,
  val apps: Map<String, AppThere> = emptyMap(),
  val ai: AiWorks? = null,
  /** The apps that can keep files, and whether they have a place for them. */
  val files: Map<String, Boolean> = emptyMap(),
) {
  @Serializable data class AppThere(val on: Boolean, val address: String)
}

/** What works now. */
@Serializable
data class AiWorks(val text: Boolean = false, val voice: Boolean = false, val search: Boolean = false, val decide: Boolean = false, val live: Boolean = false) {
  operator fun get(part: AiPart) = when (part) {
    AiPart.Text -> text
    AiPart.Voice -> voice
    AiPart.Search -> search
    AiPart.Decide -> decide
    AiPart.Live -> live
  }
}

/** Asks the server at [address], which can be that of any app on it. */
suspend fun serverInfo(address: String, auth: BearerTokenProvider?, engine: HttpClientEngine): ServerInfo =
  CocoHttp.client(address, engine, auth).use { it.get("info").body() }
