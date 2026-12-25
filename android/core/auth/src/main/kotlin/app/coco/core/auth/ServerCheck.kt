package app.coco.core.auth

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import javax.net.ssl.SSLException

/**
 * Looks at the server addresses someone typed in before the app uses them: well formed ([ServerUrlRule]), reachable, and
 * a Coco server (every one answers `GET /health` without signing in). Says what is wrong with each in plain words.
 */
class ServerCheck(private val allowLocalHttp: Boolean, engine: HttpClientEngine = OkHttp.create()) : AutoCloseable {
  /** [servers] is null when something is wrong; the errors say what. */
  data class Result(val servers: ServerUrls? = null, val authError: String? = null, val serverError: String? = null)

  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) {
      requestTimeoutMillis = 15_000
      connectTimeoutMillis = 10_000
    }
  }

  suspend fun check(authUrl: String, serverUrl: String): Result = coroutineScope {
    val auth = async { problem(authUrl) }
    val server = async { problem(serverUrl) }
    val authError = auth.await()
    val serverError = server.await()
    if (authError != null || serverError != null) Result(authError = authError, serverError = serverError)
    else Result(ServerUrls(normalized(authUrl).getOrThrow(), normalized(serverUrl).getOrThrow()))
  }

  private fun normalized(input: String) = ServerUrlRule.check(ServerUrlRule.withScheme(input), allowLocalHttp)

  private suspend fun problem(input: String): String? {
    if (input.isBlank()) return "Enter an address."
    val url = normalized(input).getOrElse { return "${it.message}." }
    val host = URI(url).authority
    return try {
      val res = http.get("$url/health")
      if (res.status.value == 200 && isCoco(res.bodyAsText())) null
      else if (res.status.value >= 500) "$host has a problem right now (${res.status.value}). Try again in a moment."
      else "$host answers, but it isn't a Coco server. Check the address."
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      when {
        e is UnknownHostException || e is UnresolvedAddressException -> "There is no server called $host. Check the spelling and your internet connection."
        e is SSLException -> "The connection to $host isn't secure: its certificate isn't valid."
        else -> "Couldn't reach $host. Check the address and your internet connection."
      }
    }
  }

  /** `{"ok":true}` or `{"status":"ok",…}`. */
  private fun isCoco(body: String): Boolean = runCatching {
    val o = CocoJson.parseToJsonElement(body).jsonObject
    o["ok"]?.jsonPrimitive?.booleanOrNull == true || o["status"]?.jsonPrimitive?.contentOrNull == "ok"
  }.getOrDefault(false)

  override fun close() = http.close()
}
