package app.coco.assistant.account

import android.util.Log
import app.coco.core.auth.TokenCipher
import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.Base64

/** [Out]: with what went wrong, if something did. [Waiting]: for the user to enter the [Waiting.code] on ChatGPT's page, once there is one. */
sealed interface LoginState {
  data class Out(val error: String? = null) : LoginState
  data class Waiting(val code: String? = null) : LoginState
  data object In : LoginState
}

/** ChatGPT has to be connected (again) first. */
class NotConnected : Exception()

private class SignInFailed(message: String) : Exception(message)

/**
 * The user's own ChatGPT plan, the way OpenAI's Codex signs in to it on a device without a browser: a code that they enter on OpenAI's
 * page. The login stays on this phone, sealed with a key that never leaves it, and is renewed here.
 */
class ChatGpt(
  private val http: HttpClient,
  private val store: KeyValueStore,
  private val cipher: TokenCipher,
  private val scope: CoroutineScope,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  @Serializable
  private data class Login(val access: String, val refresh: String, val accountId: String)

  private val oneAtATime = Mutex()
  private val _state = MutableStateFlow<LoginState>(if (read() == null) LoginState.Out() else LoginState.In)
  val state: StateFlow<LoginState> = _state
  private var work: Job? = null

  fun signIn() {
    if (_state.value is LoginState.Waiting) return
    _state.value = LoginState.Waiting()
    work = scope.launch {
      _state.value = try {
        val login = login()
        oneAtATime.withLock { write(login) }
        LoginState.In
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "Not signed in to ChatGPT", e)
        LoginState.Out(if (e is SignInFailed) e.message else "No connection. Try again.")
      }
    }
  }

  /** Stops signing in, or signs out. */
  fun signOut() {
    work?.cancel()
    write(null)
    _state.value = LoginState.Out()
  }

  /**
   * What a call on the plan carries. [refused]: the `Authorization` ChatGPT just didn't take, which can happen long before its time is
   * over. Throws [NotConnected] when there is no login, or it ended.
   */
  suspend fun headers(refused: String? = null): Map<String, String> {
    // What renews the login works once: whoever needs a fresh one waits for the same, and it is kept even if they leave meanwhile.
    val login = scope.async {
      oneAtATime.withLock {
        val now = read() ?: throw NotConnected()
        if (refused != "Bearer ${now.access}" && endOf(now.access) - clock() > RENEW_BEFORE_MS) now else renew(now)
      }
    }.await()
    return mapOf("Authorization" to "Bearer ${login.access}", "chatgpt-account-id" to login.accountId)
  }

  private suspend fun renew(old: Login): Login {
    val answer = post("/oauth/token") {
      put("client_id", CLIENT)
      put("grant_type", "refresh_token")
      put("refresh_token", old.refresh)
    }
    if (answer.status.value == 400 || answer.status.value == 401) {
      Log.w("Coco", "ChatGPT ended the login: ${answer.status}")
      write(null)
      _state.value = LoginState.Out("The ChatGPT login ended. Connect it again.")
      throw NotConnected()
    }
    if (!answer.status.isSuccess()) throw IOException("ChatGPT didn't renew the login: ${answer.status}")
    val got = answer.json()
    val new = Login(got.text("access_token") ?: old.access, got.text("refresh_token") ?: old.refresh, got.text("id_token")?.let(::accountOf) ?: old.accountId)
    write(new)
    return new
  }

  private suspend fun login(): Login {
    val asked = post("/api/accounts/deviceauth/usercode") { put("client_id", CLIENT) }.takeIf { it.status.isSuccess() }?.json()
    val device = asked?.text("device_auth_id")
    val code = asked?.text("user_code") ?: asked?.text("usercode")
    if (device == null || code == null) throw SignInFailed("ChatGPT didn't give a code. Try again in a moment.")
    _state.value = LoginState.Waiting(code)
    val until = clock() + CODE_MS
    val pause = (asked.text("interval")?.toLongOrNull() ?: 5).coerceIn(3, 30) * 1000
    while (true) {
      delay(pause)
      // The user is in the browser, where Android may cut this app off for a while.
      val answer = try {
        post("/api/accounts/deviceauth/token") {
          put("device_auth_id", device)
          put("user_code", code)
        }
      } catch (_: IOException) {
        null
      }
      if (answer?.status?.isSuccess() == true) return approved(answer.json())
      if (answer != null && answer.status.value !in NOT_YET) throw SignInFailed("ChatGPT refused the sign-in (${answer.status.value}). Try again.")
      if (clock() > until) throw SignInFailed("The code is too old by now. Get a new one.")
    }
  }

  private suspend fun approved(approval: JsonObject): Login {
    val answer = http.submitForm(
      "$AT/oauth/token",
      parameters {
        append("grant_type", "authorization_code")
        append("client_id", CLIENT)
        append("code", approval.text("authorization_code").orEmpty())
        append("code_verifier", approval.text("code_verifier").orEmpty())
        append("redirect_uri", "$AT/deviceauth/callback")
      },
    )
    val got = answer.takeIf { it.status.isSuccess() }?.json()
    val access = got?.text("access_token")
    val refresh = got?.text("refresh_token")
    val account = got?.text("id_token")?.let(::accountOf)
    if (access == null || refresh == null || account == null) throw SignInFailed("ChatGPT refused the sign-in (${answer.status.value}). Try again.")
    return Login(access, refresh, account)
  }

  /** Also null when it can't be opened: a backup from another phone. */
  private fun read(): Login? = runCatching { store.getString(KEY)?.let { CocoJson.decodeFromString<Login>(cipher.decrypt(Base64.getDecoder().decode(it)).decodeToString()) } }.getOrNull()

  /** On the disk before it goes on: the login it takes the place of is of no use any more. */
  private fun write(login: Login?) = store.edit(commit = true) {
    putString(KEY, login?.let { Base64.getEncoder().encodeToString(cipher.encrypt(CocoJson.encodeToString(it).encodeToByteArray())) })
  }

  private fun claims(jwt: String) = CocoJson.parseToJsonElement(Base64.getUrlDecoder().decode(jwt.split(".")[1]).decodeToString()) as JsonObject
  private fun accountOf(idToken: String): String? = runCatching { (claims(idToken)["https://api.openai.com/auth"] as JsonObject).text("chatgpt_account_id") }.getOrNull()

  /** One that doesn't say is renewed when it is refused. */
  private fun endOf(access: String): Long = runCatching { (claims(access)["exp"] as JsonPrimitive).longOrNull!! * 1000 }.getOrDefault(Long.MAX_VALUE)

  private suspend fun post(path: String, body: JsonObjectBuilder.() -> Unit): HttpResponse = http.post(AT + path) {
    contentType(ContentType.Application.Json)
    setBody(buildJsonObject(body).toString())
  }

  private suspend fun HttpResponse.json(): JsonObject =
    runCatching { CocoJson.parseToJsonElement(bodyAsText()) as JsonObject }.getOrElse { throw SignInFailed("ChatGPT answered something unexpected. Try again.") }

  private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

  companion object {
    private const val AT = "https://auth.openai.com"

    /** Where the code is entered. */
    const val PAGE = "$AT/codex/device"

    /** The public OAuth client of the Codex CLI. */
    private const val CLIENT = "app_EMoamEEZ73f0CkXaXp7hrann"
    private const val CODE_MS = 15 * 60_000L
    private const val RENEW_BEFORE_MS = 5 * 60_000L
    private const val KEY = "login"

    /** What it answers until the code is entered. */
    private val NOT_YET = setOf(403, 404)
  }
}
