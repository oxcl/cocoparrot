package app.coco.core.cloud

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import app.coco.core.auth.SealedStore
import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Url
import io.ktor.http.parameters
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Where the person signs in at Cloudflare. */
interface CloudBrowser {
  fun open(url: String)

  /** Signed in there: the app comes to the front again. */
  fun close()
}

/** The browser over [activity], in the same task, which is why Android lets the app come back by itself. */
class ActivityBrowser(private val activity: Activity) : CloudBrowser {
  override fun open(url: String) = try {
    CustomTabsIntent.Builder().build().launchUrl(activity, url.toUri())
  } catch (_: ActivityNotFoundException) {
    throw SetupException("This phone has no browser to sign in with.")
  }

  override fun close() = activity.startActivity(Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
}

/**
 * "Sign in with Cloudflare": OAuth for an app that can't keep a secret (authorization code with PKCE). [client] is the public
 * id Coco is registered under at Cloudflare. Cloudflare sends the browser back to an address on the phone itself (it takes
 * no app links), where the app listens only as long as it takes. What it gives is kept sealed and stays in this app.
 */
internal class CloudLogin(
  private val store: SealedStore,
  engine: HttpClientEngine,
  private val client: String = CLIENT,
  private val port: Int = PORT,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  @Serializable internal data class Grant(val refresh: String, val access: String, val until: Long)

  @Serializable private data class Answer(val access_token: String? = null, val refresh_token: String? = null, val expires_in: Long = 0, val error: String? = null)

  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) { requestTimeoutMillis = 30_000 }
  }
  private val redirect = "http://127.0.0.1:$port/cloudflare"
  private val turn = Mutex()
  private var grant = store.read(KEY, Grant.serializer())

  val isIn: Boolean get() = grant != null

  /** Returns once the person has let the app in, on Cloudflare's page in [browser]. */
  suspend fun signIn(scopes: List<String>, browser: CloudBrowser) {
    val verifier = ServerKeys.token(32)
    val state = ServerKeys.token(16)
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
    val query = listOf(
      "response_type" to "code", "client_id" to client, "redirect_uri" to redirect, "scope" to scopes.joinToString(" "),
      "state" to state, "code_challenge" to challenge, "code_challenge_method" to "S256",
    ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    val code = withContext(Dispatchers.IO) { answerTo(state) { browser.open("$AT/auth?$query") } }
    browser.close()
    turn.withLock {
      val answer = ask("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier)
      if (!keep(answer, null)) throw SetupException("Cloudflare didn't let the app in (${answer.error ?: "no answer"}). Try again.")
    }
  }

  /** For the next call: a fresh one when the last is over. Cloudflare may replace what renews it each time, so it is kept at once. */
  suspend fun token(): String = turn.withLock {
    val now = grant ?: throw SignInAgainException()
    if (clock() < now.until - 60_000) return now.access
    val answer = ask("grant_type" to "refresh_token", "refresh_token" to now.refresh)
    if (!keep(answer, now.refresh)) {
      write(null)
      throw SignInAgainException()
    }
    grant!!.access
  }

  /** Cloudflare forgets it too. Without a connection only the phone does; it can be taken back on Cloudflare's page. */
  suspend fun signOut(): Unit = turn.withLock {
    val now = grant
    write(null)
    if (now != null) runCatching { http.submitForm("$AT/revoke", parameters { append("client_id", client); append("token", now.refresh) }) }
  }

  private suspend fun ask(vararg fields: Pair<String, String>): Answer {
    val response = http.submitForm("$AT/token", parameters { append("client_id", client); fields.forEach { (k, v) -> append(k, v) } })
    // Only a refusal ends the sign-in, not a Cloudflare that is busy.
    if (response.status.value >= 500 || response.status.value == 429) throw IOException("Cloudflare answered ${response.status.value}")
    return runCatching { CocoJson.decodeFromString(Answer.serializer(), response.bodyAsText()) }.getOrElse { Answer(error = "HTTP ${response.status.value}") }
  }

  private fun keep(answer: Answer, refresh: String?): Boolean {
    write(Grant(answer.refresh_token ?: refresh ?: return false, answer.access_token ?: return false, clock() + answer.expires_in * 1000))
    return true
  }

  private fun write(new: Grant?) {
    grant = new
    store.write(KEY, new, Grant.serializer())
  }

  /** Listens on the phone, [open]s the page and returns the code the browser brings back. */
  private suspend fun answerTo(state: String, open: () -> Unit): String = withContext(Dispatchers.IO) {
    ServerSocket().use { server ->
      server.reuseAddress = true
      try {
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
      } catch (_: BindException) {
        throw SetupException("Another Coco app is just signing in. Finish it there, then try again.")
      }
      server.soTimeout = 500 // looks this often whether the person gave up
      open()
      val end = clock() + PATIENCE_MS
      while (clock() < end) {
        ensureActive()
        val caller = try {
          server.accept()
        } catch (_: SocketTimeoutException) {
          continue
        }
        // Anything on the phone can call here: only the right [state] counts.
        val asked = caller.use {
          try {
            it.soTimeout = 2_000
            val line = it.getInputStream().bufferedReader().readLine().orEmpty().take(8_192)
            val url = Url("http://127.0.0.1" + line.split(" ").getOrElse(1) { "/" })
            val ours = url.encodedPath == "/cloudflare" && url.parameters["state"] == state
            it.getOutputStream().write(page(ours).encodeToByteArray())
            url.parameters.takeIf { ours }
          } catch (_: IOException) {
            null
          } catch (_: IllegalArgumentException) {
            null
          }
        } ?: continue
        return@withContext asked["code"] ?: throw SetupException(if (asked["error"] == "access_denied") "You didn't let the app in. Nothing was changed." else "Cloudflare refused: ${asked["error_description"] ?: asked["error"]}")
      }
      throw SetupException("Nobody signed in at Cloudflare. Try again.")
    }
  }

  private fun page(ours: Boolean): String {
    val body = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Coco</title>
      <body style="font:18px system-ui;padding:2em;color-scheme:light dark">${if (ours) "Done. You can go back to the app." else "Nothing here."}"""
    return "HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.encodeToByteArray().size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n$body"
  }

  internal companion object {
    /** Coco's own at Cloudflare. It isn't a secret: every app of this kind shows it. */
    const val CLIENT = "08df6b19490a3e4d8cb3f1ff3233d93f"
    const val PORT = 47631
    private const val AT = "https://dash.cloudflare.com/oauth2"
    private const val KEY = "login"
    private const val PATIENCE_MS = 10 * 60_000L

    /** What the app asks for. Only an app that keeps files needs R2, which not every account has. */
    fun scopes(files: Boolean) = listOfNotNull("account-settings.read", "workers-scripts.edit", "d1.write", "workers-r2.write".takeIf { files }, "offline_access")
  }
}

/** The person took the app's access back, or it ended. */
class SignInAgainException : SetupException("Cloudflare wants you to sign in again.")
