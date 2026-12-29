package app.coco.cloud.server

import app.coco.core.cloud.AiPart
import app.coco.core.cloud.LiveAccess
import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable

/** Who does a part of the AI (workers/coco, ai.ts): [who] is one of the constants below, or empty while nothing was chosen. */
@Serializable
data class AiChoice(val who: String = "", val url: String = "", val model: String = "", val hasKey: Boolean = false) {
  companion object {
    const val CLOUDFLARE = "cloudflare"
    const val CHATGPT = "chatgpt"
    const val EXA = "exa"
    const val TINYFISH = "tinyfish"
    /** What writes also decides. */
    const val LLM = "llm"
    /** A service of the person's own, by its [url]. */
    const val OWN = "own"
    const val OFF = "off"
  }
}

/** [key]: empty leaves the one that is there. */
@Serializable data class AiAsked(val who: String, val url: String? = null, val model: String? = null, val key: String? = null)

@Serializable
data class AiChoices(val text: AiChoice = AiChoice(), val voice: AiChoice = AiChoice(), val search: AiChoice = AiChoice(), val decide: AiChoice = AiChoice(), val live: AiChoice = AiChoice()) {
  operator fun get(part: AiPart) = when (part) {
    AiPart.Text -> text
    AiPart.Voice -> voice
    AiPart.Search -> search
    AiPart.Decide -> decide
    AiPart.Live -> live
  }
}

/** What only Coco Cloud may set on the server (workers/coco, cloud.ts), at [address]. */
class ServerApi(address: String, auth: BearerTokenProvider, engine: HttpClientEngine) : AutoCloseable {
  @Serializable private data class On(val on: Boolean)
  @Serializable private data class Refused(val refused: String?)

  private val http = CocoHttp.client("$address/api/v1/", engine, auth)

  suspend fun turn(app: String, on: Boolean) { http.put("apps/$app") { setBody(On(on)) } }
  suspend fun ai(): AiChoices = http.get("ai").body()
  suspend fun choose(part: AiPart, asked: AiAsked) { http.put("ai/${part.name.lowercase()}") { setBody(asked) } }
  suspend fun liveAccess(refused: String?): LiveAccess = http.post("ai/live/access") { setBody(Refused(refused)) }.body()

  override fun close() = http.close()
}
