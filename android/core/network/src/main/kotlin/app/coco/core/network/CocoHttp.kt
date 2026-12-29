package app.coco.core.network

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder

/** The one JSON configuration every Coco client uses. */
val CocoJson: Json = Json {
  ignoreUnknownKeys = true
  coerceInputValues = true
  explicitNulls = false // unset optional fields are left out of request bodies
  encodeDefaults = true
}

/**
 * An HTTP error answer from a Coco server. Bodies are `{error, message?}`: [code] is `error` (a machine code such as
 * `invalid_credentials`, or a sentence where an endpoint sends only `error`), the message is `message` or else
 * `error`. [details] is the whole body (e.g. `retryAfter`). Network failures stay IOExceptions, so "offline" and "refused" differ.
 */
class ApiException(
  val status: Int,
  val code: String?,
  message: String,
  val details: JsonObject? = null,
) : Exception(message) {
  val isUnauthorized get() = status == HttpStatusCode.Unauthorized.value
  val isForbidden get() = status == HttpStatusCode.Forbidden.value

  /** The server couldn't do it just now (it failed, is being deployed, or is busy): the same request may work later. */
  val isTemporary get() = status >= 500 || status == HttpStatusCode.RequestTimeout.value || status == HttpStatusCode.TooManyRequests.value

  companion object {
    fun from(status: Int, body: String): ApiException {
      val obj = runCatching { CocoJson.parseToJsonElement(body).jsonObject }.getOrNull()
      val code = obj?.get("error")?.jsonPrimitive?.contentOrNull
      val message = obj?.get("message")?.jsonPrimitive?.contentOrNull
      return ApiException(status, code, message ?: code ?: "HTTP $status", obj)
    }
  }
}

/**
 * Supplies the access token for a client's requests and a fresh one when the server rejects it (401). core:auth's
 * CocoAccount implements this with automatic refresh.
 */
interface BearerTokenProvider {
  /** A token to send now (refreshed first if it's about to expire), or null to send the request without one. */
  suspend fun accessToken(): String?

  /** The server answered 401 to [rejected]: a newer token to retry once with, or null (give up; signed out). */
  suspend fun refreshAfterRejected(rejected: String): String?
}

/** Set on a request to skip the bearer token (e.g. a sign-in call made through an authenticated client). */
val SkipAuth = AttributeKey<Boolean>("CocoSkipAuth")

/**
 * Builds the HTTP client every Coco app uses for its own backend and for Coco Auth: OkHttp engine, [CocoJson],
 * timeouts, JSON content type, every non-2xx answer turned into an [ApiException], and (with [auth]) the bearer token
 * added to each request with one retry after a refresh on 401.
 *
 * [baseUrl] is read for each request, so a server URL changed in settings applies without a new client. Paths in
 * requests are relative to it ("api/me") or absolute ("/api/me").
 */
object CocoHttp {
  /** `birthday/974759`: this app and its version code, said to its server with every request. CocoAuth.init sets it. */
  @Volatile var app: String? = null

  fun client(
    baseUrl: () -> String,
    engine: HttpClientEngine = engine(),
    auth: BearerTokenProvider? = null,
    websockets: Boolean = false,
    requestTimeoutMs: Long = 60_000,
    configure: HttpClientConfig<*>.() -> Unit = {},
  ): HttpClient = HttpClient(engine) {
    expectSuccess = false // CocoCalls maps errors (after a possible auth retry)
    // A redirect would carry the request, a refresh token in its body included, to wherever the answer says.
    followRedirects = false
    install(ContentNegotiation) { json(CocoJson) }
    install(HttpTimeout) {
      requestTimeoutMillis = requestTimeoutMs
      connectTimeoutMillis = 15_000
    }
    if (websockets) install(WebSockets)
    defaultRequest {
      url(baseUrl().trimEnd('/') + "/")
      contentType(ContentType.Application.Json)
    }
    install(cocoCalls(baseUrl, auth))
    configure()
  }

  /** The OkHttp engine of every Coco client. A client with WebSockets needs this one (see [RefusedUpgrade]). */
  fun engine(): HttpClientEngine = OkHttp.create { addInterceptor(::reportRefusedUpgrade) }

  fun client(baseUrl: String, engine: HttpClientEngine = engine(), auth: BearerTokenProvider? = null) =
    client({ baseUrl }, engine, auth)

  private fun sameOrigin(request: HttpRequestBuilder, base: String): Boolean {
    val server = Url(base)
    val secure = server.protocol.name == "https"
    val url = request.url.build()
    val scheme = url.protocol.name
    return url.host.equals(server.host, ignoreCase = true) && url.port == server.port &&
      (scheme == server.protocol.name || scheme == if (secure) "wss" else "ws")
  }

  private fun cocoCalls(baseUrl: () -> String, auth: BearerTokenProvider?) = createClientPlugin("CocoCalls") {
    on(Send) { request ->
      // The token goes to the client's own server and nowhere else.
      val anonymous = auth == null || request.attributes.getOrNull(SkipAuth) == true || !sameOrigin(request, baseUrl())
      if (auth != null) app?.let { request.headers["Coco-App"] = it }
      val token = if (anonymous) null else auth!!.accessToken()
      token?.let { request.bearer(it) }
      suspend fun send() = try {
        proceed(request)
      } catch (e: IOException) {
        throw generateSequence<Throwable>(e) { it.cause }.filterIsInstance<RefusedUpgrade>().firstOrNull()?.error?.also(ServerRefusal::hear) ?: e
      }
      var call = send()
      if (token != null && call.response.status == HttpStatusCode.Unauthorized) {
        val fresh = auth!!.refreshAfterRejected(token)
        if (fresh != null) {
          request.bearer(fresh)
          call = send()
        }
      }
      call.response.throwIfError()
      call
    }
  }

  private fun HttpRequestBuilder.bearer(token: String) {
    headers.remove(HttpHeaders.Authorization)
    headers.append(HttpHeaders.Authorization, "Bearer $token")
  }

  private suspend fun HttpResponse.throwIfError() {
    // 101 (WebSocket upgrade) and 2xx are fine.
    if (status.value in 100..299) return
    throw ApiException.from(status.value, runCatching { bodyAsText() }.getOrDefault("")).also(ServerRefusal::hear)
  }
}

/**
 * Ktor's OkHttp engine hands a refused WebSocket upgrade on as a response only for 401; for any other status the call
 * just fails, without status or body. So the answer is read here, and CocoCalls turns this into the [ApiException].
 */
private class RefusedUpgrade(val error: ApiException) : IOException(error.message)

private fun reportRefusedUpgrade(chain: Interceptor.Chain): Response {
  val response = chain.proceed(chain.request())
  val upgrade = chain.request().header(HttpHeaders.Upgrade) != null
  if (!upgrade || response.code < 400 || response.code == HttpStatusCode.Unauthorized.value) return response
  val body = response.use { r -> runCatching { r.peekBody(64 * 1024).string() }.getOrDefault("") }
  throw RefusedUpgrade(ApiException.from(response.code, body))
}

/** Encodes one path segment completely (including '/', '+', '=' and spaces as %20): message ids are opaque. */
fun pathSegment(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
