package app.coco.core.auth

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import javax.net.ssl.SSLException

/**
 * Looks at the server's address someone typed in before the app uses it: well formed ([ServerUrlRule]), reachable, and Coco's
 * server, which has everything below its one address (workers/coco). Says what is wrong with it in plain words.
 */
class ServerCheck(private val allowLocalHttp: Boolean, engine: HttpClientEngine = OkHttp.create()) : AutoCloseable {
  /** [servers] is null when something is wrong; [error] says what. */
  data class Result(val servers: ServerUrls? = null, val error: String? = null)

  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) {
      requestTimeoutMillis = 15_000
      connectTimeoutMillis = 10_000
    }
  }

  /** [place]: where the app is on it. */
  suspend fun check(address: String, place: String): Result {
    if (address.isBlank()) return Result(error = "Enter an address.")
    val url = normalized(address).getOrElse { return Result(error = "${it.message}.") }
    return problem(url)?.let { Result(error = it) } ?: Result(ServerUrls("$url/auth", "$url/$place"))
  }

  private fun normalized(input: String) = ServerUrlRule.check(ServerUrlRule.withScheme(input), allowLocalHttp)

  private suspend fun problem(url: String): String? {
    val host = URI(url).authority
    return try {
      val res = http.get("$url/auth/health")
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
