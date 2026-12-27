package app.coco.birthday.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.voice.VoiceClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.post
import io.ktor.client.request.setBody

/**
 * HTTP client for the birthday Worker (docs/birthday/API.md). Every call carries the Coco Auth access token from
 * [auth]; errors are core:network ApiExceptions. [serverUrl] is read per request.
 */
class BirthdayApi(
  serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = CocoHttp.engine(),
) : AutoCloseable {
  private val http = CocoHttp.client(
    baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" },
    engine = engine,
    auth = auth,
    requestTimeoutMs = 30_000,
  )

  /** Voice to text (the shared core:voice client). */
  val voice = VoiceClient(http, "transcribe")

  /** Sends what changed here, answers with everything there is (docs/birthday/API.md "Sync"). */
  suspend fun sync(request: SyncRequest): SyncResponse = http.post("sync") { setBody(request) }.body()

  override fun close() = http.close()
}
