package app.coco.cloud.cloudflare

import android.util.Log
import app.coco.cloud.server.SetupException
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** [code]: what the person enters on OpenAI's page. */
data class ChatGptState(val waiting: Boolean = false, val code: String? = null, val error: String? = null)

/**
 * "Sign in with ChatGPT", the way OpenAI's Codex does it on a device without a browser: a code that the person enters on OpenAI's
 * page. What comes out of it goes to the person's own server, which renews it from then on (workers/ai, chatgpt.ts); nothing of it
 * is kept here. It lives as long as the app, so leaving the page for the browser breaks nothing.
 */
class ChatGptSignIn internal constructor(
  engine: HttpClientEngine,
  private val scope: CoroutineScope,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) { requestTimeoutMillis = 30_000 }
  }
  private val _state = MutableStateFlow(ChatGptState())
  val state: StateFlow<ChatGptState> = _state.asStateFlow()
  private var work: Job? = null

  /** Gets a code. [onLogin] is given the login once the person has entered it. */
  fun signIn(onLogin: (String) -> Unit) {
    if (_state.value.waiting) return
    _state.value = ChatGptState(waiting = true)
    work = scope.launch {
      try {
        onLogin(login())
        _state.value = ChatGptState()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("CocoCloud", "Not signed in to ChatGPT", e)
        _state.value = ChatGptState(error = if (e is SetupException) e.message else "No connection. Try again.")
      }
    }
  }

  fun stop() {
    work?.cancel()
    _state.value = ChatGptState()
  }

  private suspend fun login(): String {
    val asked = post("usercode") { put("client_id", CLIENT) }.takeIf { it.status.isSuccess() }?.json() ?: throw SetupException("ChatGPT didn't give a code. Try again in a moment.")
    val device = asked.text("device_auth_id")
    val code = asked.text("user_code") ?: asked.text("usercode")
    if (device == null || code == null) throw SetupException("ChatGPT didn't give a code. Try again in a moment.")
    _state.update { it.copy(code = code) }
    val until = clock() + CODE_MS
    val pause = (asked.text("interval")?.toLongOrNull() ?: 5).coerceIn(3, 30) * 1000
    while (true) {
      delay(pause)
      // The person is in the browser, where Android may cut this app off for a while.
      val answer = try { post("token") { put("device_auth_id", device); put("user_code", code) } } catch (_: IOException) { null }
      if (answer?.status?.isSuccess() == true) return tokens(answer.json())
      if (answer != null && answer.status.value !in NOT_YET) throw SetupException("ChatGPT refused the sign-in (${answer.status.value}). Try again.")
      if (clock() > until) throw SetupException("The code is too old by now. Get a new one.")
    }
  }

  private suspend fun tokens(approved: JsonObject): String {
    val answer = http.submitForm(
      "$AT/oauth/token",
      parameters {
        append("grant_type", "authorization_code")
        append("client_id", CLIENT)
        append("code", approved.text("authorization_code").orEmpty())
        append("code_verifier", approved.text("code_verifier").orEmpty())
        append("redirect_uri", "$AT/deviceauth/callback")
      },
    )
    val got = answer.takeIf { it.status.isSuccess() }?.json()
    val access = got?.text("access_token")
    val refresh = got?.text("refresh_token")
    val account = got?.text("id_token")?.let(::accountOf)
    if (access == null || refresh == null || account == null) throw SetupException("ChatGPT refused the sign-in (${answer.status.value}). Try again.")
    // As chatgpt.ts reads it.
    return buildJsonObject { put("access", access); put("refresh", refresh); put("accountId", account) }.toString()
  }

  private fun accountOf(idToken: String): String? = runCatching {
    val claims = CocoJson.parseToJsonElement(Base64.getUrlDecoder().decode(idToken.split(".")[1]).decodeToString()) as JsonObject
    (claims["https://api.openai.com/auth"] as JsonObject).text("chatgpt_account_id")
  }.getOrNull()

  private suspend fun post(path: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): HttpResponse =
    http.post("$AT/api/accounts/deviceauth/$path") {
      contentType(ContentType.Application.Json)
      setBody(buildJsonObject(body).toString())
    }

  private suspend fun HttpResponse.json(): JsonObject =
    runCatching { CocoJson.parseToJsonElement(bodyAsText()) as JsonObject }.getOrElse { throw SetupException("ChatGPT answered something unexpected. Try again.") }

  private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

  companion object {
    private const val AT = "https://auth.openai.com"

    /** Where the code is entered. */
    const val PAGE = "$AT/codex/device"

    /** The public OAuth client of the Codex CLI. */
    private const val CLIENT = "app_EMoamEEZ73f0CkXaXp7hrann"
    private const val CODE_MS = 15 * 60_000L

    /** What it answers until the code is entered. */
    private val NOT_YET = setOf(403, 404)
  }
}
