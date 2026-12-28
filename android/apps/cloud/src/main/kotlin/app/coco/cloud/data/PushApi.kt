package app.coco.cloud.data

import app.coco.core.network.BearerTokenProvider
import app.coco.core.network.CocoHttp
import app.coco.core.push.PushRegistration
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable data class PhoneRequest(val installationId: String, val push: PushRegistration? = null)

/** [addresses]: the ids of the addresses the server has for this phone's apps. */
@Serializable data class PhoneResponse(val addresses: List<String>, val firebaseProject: String? = null, val pushTransports: List<String>)

@Serializable private data class NewAddress(val id: String)
@Serializable private data class Project(val firebaseProject: String)

/** The push worker (docs/push/API.md), with the Coco Auth access token from [auth]. */
class PushApi(serverUrl: () -> String, auth: BearerTokenProvider?, engine: HttpClientEngine = CocoHttp.engine()) {
  private val http = CocoHttp.client(baseUrl = { serverUrl().trimEnd('/') + "/api/v1/" }, engine = engine, auth = auth)

  suspend fun register(request: PhoneRequest): PhoneResponse = http.post("phone") { setBody(request) }.body()
  suspend fun removePhone() { http.delete("phone") }

  /** When this phone's next alarm is due (null: none): the server pushes then, in case the phone dropped it. */
  suspend fun setWake(at: Long?) { http.put("wake") { setBody(buildJsonObject { put("at", at) }) } }
  suspend fun test() { http.post("test") }

  suspend fun addAddress(): String = http.post("addresses").body<NewAddress>().id
  suspend fun removeAddress(id: String) { http.delete("addresses/$id") }

  /** Gives the server the [key] of a Firebase service account; the name of its project. */
  suspend fun setFirebase(key: JsonObject): String = http.put("firebase") { setBody(key) }.body<Project>().firebaseProject
  suspend fun removeFirebase() { http.delete("firebase") }
}
