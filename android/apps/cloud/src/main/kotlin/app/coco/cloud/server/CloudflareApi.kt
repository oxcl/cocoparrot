package app.coco.cloud.server

import app.coco.core.network.CocoJson
import app.coco.core.network.pathSegment
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Cloudflare refused something. [code] is its own number for why; 0 when it gave none. */
class CloudflareException(val status: Int, val code: Int, message: String) : Exception(message)

@Serializable data class CloudflareAccount(val id: String, val name: String)

/** One file of a multipart upload. */
internal class Part(val name: String, val type: String, val bytes: ByteArray, val fileName: String? = name)

/** The few calls of Cloudflare's API that setting up a server takes. [token] is asked for before each one. */
class CloudflareApi(private val token: suspend () -> String, engine: HttpClientEngine = OkHttp.create()) {
  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false // the token goes nowhere else
    install(HttpTimeout) {
      requestTimeoutMillis = 120_000
      connectTimeoutMillis = 15_000
    }
  }

  suspend fun accounts(): List<CloudflareAccount> = CocoJson.decodeFromJsonElement(call(HttpMethod.Get, "accounts?per_page=50"))

  // ---------- Workers ----------

  /** The name the account's workers.dev addresses end in; null while it has none. */
  internal suspend fun subdomain(account: String): String? = absent {
    call(HttpMethod.Get, "accounts/$account/workers/subdomain").jsonObject["subdomain"]?.jsonPrimitive?.content?.ifEmpty { null }
  }

  internal suspend fun createSubdomain(account: String, name: String) {
    call(HttpMethod.Put, "accounts/$account/workers/subdomain", buildJsonObject { put("subdomain", name) })
  }

  /** Every worker of the account with the tag of its last Durable Object migration (null: none). */
  internal suspend fun workers(account: String): Map<String, String?> =
    (call(HttpMethod.Get, "accounts/$account/workers/scripts") as JsonArray).associate {
      val o = it.jsonObject
      o.getValue("id").jsonPrimitive.content to (o["migration_tag"] as? JsonPrimitive)?.takeIf { t -> t !is JsonNull }?.content
    }

  internal suspend fun bindings(account: String, worker: String): List<JsonObject> =
    (call(HttpMethod.Get, "accounts/$account/workers/scripts/${pathSegment(worker)}/settings").jsonObject["bindings"] as? JsonArray).orEmpty().map { it.jsonObject }

  internal suspend fun changeBindings(account: String, worker: String, bindings: List<JsonObject>) {
    val settings = buildJsonObject { put("bindings", JsonArray(bindings)) }
    call(HttpMethod.Patch, "accounts/$account/workers/scripts/${pathSegment(worker)}/settings", listOf(Part("settings", "application/json", settings.toString().encodeToByteArray(), null)))
  }

  internal suspend fun upload(account: String, worker: String, parts: List<Part>) {
    call(HttpMethod.Put, "accounts/$account/workers/scripts/${pathSegment(worker)}", parts)
  }

  internal suspend fun setSecret(account: String, worker: String, name: String, text: String) {
    call(HttpMethod.Put, "accounts/$account/workers/scripts/${pathSegment(worker)}/secrets", buildJsonObject { put("name", name); put("text", text); put("type", "secret_text") })
  }

  /** The version of [worker] that runs: Cloudflare keeps the ones before it. */
  internal suspend fun running(account: String, worker: String): String? {
    val deployments = call(HttpMethod.Get, "accounts/$account/workers/scripts/${pathSegment(worker)}/deployments").jsonObject["deployments"] as? JsonArray
    val versions = deployments?.firstOrNull()?.jsonObject?.get("versions") as? JsonArray
    return versions?.maxByOrNull { it.jsonObject["percentage"]?.jsonPrimitive?.doubleOrNull ?: 0.0 }?.jsonObject?.get("version_id")?.jsonPrimitive?.content
  }

  internal suspend fun runAgain(account: String, worker: String, version: String) {
    call(HttpMethod.Post, "accounts/$account/workers/scripts/${pathSegment(worker)}/deployments", buildJsonObject {
      put("strategy", "percentage")
      put("versions", buildJsonArray { add(buildJsonObject { put("version_id", version); put("percentage", 100) }) })
    })
  }

  internal suspend fun publish(account: String, worker: String) {
    call(HttpMethod.Post, "accounts/$account/workers/scripts/${pathSegment(worker)}/subdomain", buildJsonObject {
      put("enabled", true)
      put("previews_enabled", false)
    })
  }

  internal suspend fun schedule(account: String, worker: String, crons: List<String>) {
    call(HttpMethod.Put, "accounts/$account/workers/scripts/${pathSegment(worker)}/schedules", buildJsonArray {
      crons.forEach { add(buildJsonObject { put("cron", it) }) }
    })
  }

  /** Says which files the worker is to have. Cloudflare answers with the ones it wants, in the groups it wants them in. */
  internal suspend fun startAssets(account: String, worker: String, files: List<ServerManifest.Asset>): AssetUpload =
    CocoJson.decodeFromJsonElement(
      call(HttpMethod.Post, "accounts/$account/workers/scripts/${pathSegment(worker)}/assets-upload-session", buildJsonObject {
        put("manifest", buildJsonObject {
          files.forEach { put(it.path, buildJsonObject { put("hash", it.hash); put("size", it.size) }) }
        })
      }),
    )

  /** Returns the ticket that attaches the files, which comes with the last group. */
  internal suspend fun sendAssets(account: String, upload: String, parts: List<Part>): String? =
    (call(HttpMethod.Post, "accounts/$account/workers/assets/upload?base64=true", parts, bearer = upload) as? JsonObject)?.get("jwt")?.jsonPrimitive?.contentOrNull

  // ---------- D1 and R2 ----------

  internal suspend fun database(account: String, name: String): String? =
    (call(HttpMethod.Get, "accounts/$account/d1/database?name=${pathSegment(name)}&per_page=100") as JsonArray).map { it.jsonObject }
      .firstOrNull { it.getValue("name").jsonPrimitive.content == name } // it finds names that only contain it, too
      ?.getValue("uuid")?.jsonPrimitive?.content

  internal suspend fun createDatabase(account: String, name: String): String =
    call(HttpMethod.Post, "accounts/$account/d1/database", buildJsonObject { put("name", name) }).jsonObject.getValue("uuid").jsonPrimitive.content

  /** The rows of the last statement in [sql]. Several statements are one transaction, but take no [params]. */
  internal suspend fun query(account: String, database: String, sql: String, vararg params: Any): List<JsonObject> {
    val answer = call(HttpMethod.Post, "accounts/$account/d1/database/$database/query", buildJsonObject {
      put("sql", sql)
      if (params.isNotEmpty()) put("params", buildJsonArray { params.forEach { add(JsonPrimitive(it.toString())) } })
    })
    return ((answer as JsonArray).last().jsonObject["results"] as? JsonArray).orEmpty().map { it.jsonObject }
  }

  /** What the database can be put back to. */
  internal suspend fun bookmark(account: String, database: String): String =
    call(HttpMethod.Get, "accounts/$account/d1/database/$database/time_travel/bookmark").jsonObject.getValue("bookmark").jsonPrimitive.content

  internal suspend fun restore(account: String, database: String, bookmark: String) {
    call(HttpMethod.Post, "accounts/$account/d1/database/$database/time_travel/restore?bookmark=${pathSegment(bookmark)}")
  }

  internal suspend fun hasBucket(account: String, name: String): Boolean =
    absent { call(HttpMethod.Get, "accounts/$account/r2/buckets/${pathSegment(name)}") } != null

  internal suspend fun createBucket(account: String, name: String) {
    call(HttpMethod.Post, "accounts/$account/r2/buckets", buildJsonObject { put("name", name) })
  }

  // ---------- The call ----------

  /** [body] is JSON, or the parts of a form. Answers `result`; anything but success is a [CloudflareException]. */
  private suspend fun call(method: HttpMethod, path: String, body: Any? = null, bearer: String? = null): JsonElement {
    val response = http.request("https://api.cloudflare.com/client/v4/$path") {
      this.method = method
      header(HttpHeaders.Authorization, "Bearer ${bearer ?: token()}")
      when (body) {
        is JsonElement -> setBody(TextContent(body.toString(), ContentType.Application.Json))
        is List<*> -> setBody(MultiPartFormDataContent(formData {
          body.forEach { part ->
            part as Part
            append(part.name, part.bytes, Headers.build {
              append(HttpHeaders.ContentType, part.type)
              part.fileName?.let { append(HttpHeaders.ContentDisposition, "filename=\"$it\"") }
            })
          }
        }))
      }
    }
    val answer = runCatching { CocoJson.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
    if (response.status.value in 200..299 && answer?.get("success")?.jsonPrimitive?.content == "true") return answer["result"] ?: JsonNull
    val error = (answer?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject
    throw CloudflareException(
      response.status.value,
      (error?.get("code") as? JsonPrimitive)?.intOrNull ?: 0,
      (error?.get("message") as? JsonPrimitive)?.content ?: "Cloudflare answered ${response.status.value}",
    )
  }

  private suspend fun <T> absent(block: suspend () -> T): T? = try {
    block()
  } catch (e: CloudflareException) {
    if (e.status == 404) null else throw e
  }
}

@Serializable internal data class AssetUpload(val jwt: String? = null, val buckets: List<List<String>> = emptyList())
