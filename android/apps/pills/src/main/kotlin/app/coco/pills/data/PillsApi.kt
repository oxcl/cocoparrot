package app.coco.pills.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.push.PushRegistration
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * HTTP client for the pills Worker (docs/pills/API.md). Every call carries the Coco Auth access token from [auth];
 * errors are core:network ApiExceptions. [serverUrl] is read per request.
 */
class PillsApi(
  serverUrl: () -> String,
  auth: BearerTokenProvider?,
  engine: HttpClientEngine = OkHttp.create(),
) : AutoCloseable {
  private val http = CocoHttp.client(
    baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" },
    engine = engine,
    auth = auth,
    requestTimeoutMs = 30_000,
  )

  /** [SyncBody.pills] are pills as JSON, or `{id, deleted: true, updatedAt}`. */
  suspend fun sync(request: SyncBody): SyncAnswer = http.post("sync") { setBody(request) }.body()

  /** This phone, signed in: keeps how to reach it, its time zone and session known to the server. */
  suspend fun registerDevice(request: DeviceRequest): DeviceResponse = http.post("devices") { setBody(request) }.body()

  /** How the server reaches this phone from now on; "409 push_unsupported" if it can't deliver that. Answers what it can. */
  suspend fun setPush(push: PushRegistration): List<String> = http.put("push") { setBody(push) }.body<PushResponse>().pushTransports

  suspend fun removeDevice(id: String) {
    http.delete("devices/$id")
  }

  suspend fun testPush(): TestPushResult = http.post("test-push") { setBody(emptyMap<String, String>()) }.body()

  override fun close() = http.close()
}

@Serializable data class SyncBody(
  val cursor: Long,
  val pills: List<JsonElement>,
  val doses: List<app.coco.pills.core.Dose>,
  val stock: List<app.coco.pills.core.StockEntry>,
)

@Serializable data class SyncAnswer(
  val cursor: Long,
  val more: Boolean = false,
  val pills: List<JsonElement> = emptyList(),
  val doses: List<app.coco.pills.core.Dose> = emptyList(),
  val stock: List<app.coco.pills.core.StockEntry> = emptyList(),
)

/** [push] left out: the server keeps how it reached this phone before. */
@Serializable data class DeviceRequest(val installationId: String, val name: String, val timeZone: String, val push: PushRegistration? = null)

/** [pushTransports]: the ids of the push transports this server can deliver. */
@Serializable data class DeviceResponse(val deviceId: String, val pushTransports: List<String>)

@Serializable data class PushResponse(val pushTransports: List<String>)

@Serializable data class TestPushResult(val devices: Int, val delivered: Int, val waiting: Int)
