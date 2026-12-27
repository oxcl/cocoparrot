package app.coco.core.cloud

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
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
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Shows the person a page of Cloudflare's. */
fun interface CloudBrowser {
  fun open(url: String)
}

/** The browser over [activity], in the same task. */
class ActivityBrowser(private val activity: Activity) : CloudBrowser {
  override fun open(url: String) = try {
    CustomTabsIntent.Builder().build().launchUrl(activity, url.toUri())
  } catch (_: ActivityNotFoundException) {
    throw SetupException("This phone has no browser to sign in with.")
  }
}

/** Where the browser comes back to with Cloudflare's answer. It passes that on and brings the app to the front, over the browser. */
class CloudReturnActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    intent.dataString?.let(CloudLogin.answers::tryEmit)
    packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
    finish()
  }
}

/**
 * "Sign in with Cloudflare": OAuth for an app that can't keep a secret (authorization code with PKCE). [client] is the public
 * id Coco is registered under at Cloudflare. Cloudflare takes no address of an app to come back to, so it goes to a page of
 * ours (workers/login) that opens the app named in `state` ([CloudReturnActivity]). What passes there is of no use without the
 * verifier, which never leaves the app. What renews the sign-in is kept sealed and stays in this app; an app without one of
 * its own uses that of [others].
 */
internal class CloudLogin(
  private val store: SealedStore,
  engine: HttpClientEngine,
  /** The applicationId, which is also the scheme of the address the page opens. */
  private val app: String,
  private val others: OtherLogins,
  /** Whether this app can't do without files there. */
  private val alwaysFiles: () -> Boolean,
  private val client: String = CLIENT,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  @Serializable internal data class Grant(val refresh: String, val access: String, val until: Long, val files: Boolean = false)

  @Serializable private data class Answer(val access_token: String? = null, val refresh_token: String? = null, val expires_in: Long = 0, val error: String? = null)

  private val http = HttpClient(engine) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) { requestTimeoutMillis = 30_000 }
  }
  private val turn = Mutex()

  /** While files are turned on for a server: every sign-in then has to cover them. */
  var turningOnFiles = false
  private val files get() = turningOnFiles || alwaysFiles()
  private var grant = store.read(KEY, Grant.serializer())

  /** Whether this app itself was let in. */
  val isIn: Boolean get() = grant != null

  /** Whether another Coco app on this phone was let in, to all that this one needs. */
  suspend fun othersAreIn(): Boolean = try {
    others.token(files) != null
  } catch (_: IOException) {
    false
  }

  /** Returns once the person has let the app in, on Cloudflare's page in [browser]. */
  suspend fun signIn(browser: CloudBrowser) {
    val files = files
    val verifier = ServerKeys.token(32)
    val state = "$app.${ServerKeys.token(16)}"
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
    val query = listOf(
      "response_type" to "code", "client_id" to client, "redirect_uri" to REDIRECT, "scope" to scopes(files).joinToString(" "),
      "state" to state, "code_challenge" to challenge, "code_challenge_method" to "S256",
    ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    val code = answerTo(state) { browser.open("$AT/auth?$query") }
    turn.withLock {
      val answer = ask("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT, "code_verifier" to verifier)
      if (!keep(answer, null, files)) throw SetupException("Cloudflare didn't let the app in (${answer.error ?: "no answer"}). Try again.")
    }
  }

  /** For the next call. The others are asked outside of [turn]: they may be asking this app. */
  suspend fun token(): String = own(files) ?: others.token(files) ?: throw SignInAgainException()

  /**
   * From this app's own sign-in, if it has one (that also covers [files]): a fresh one when the last is over. Cloudflare may
   * replace what renews it each time, so it is kept at once.
   */
  suspend fun own(files: Boolean = false): String? = turn.withLock {
    val now = grant?.takeIf { it.files || !files } ?: return null
    if (clock() < now.until - 60_000) return now.access
    val answer = ask("grant_type" to "refresh_token", "refresh_token" to now.refresh)
    if (!keep(answer, now.refresh, now.files)) {
      write(null)
      return null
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

  private fun keep(answer: Answer, refresh: String?, files: Boolean): Boolean {
    write(Grant(answer.refresh_token ?: refresh ?: return false, answer.access_token ?: return false, clock() + answer.expires_in * 1000, files))
    return true
  }

  private fun write(new: Grant?) {
    grant = new
    store.write(KEY, new, Grant.serializer())
  }

  /** [open]s the page and returns the code the browser brings back. Any app can open that address: only the right [state] counts. */
  private suspend fun answerTo(state: String, open: () -> Unit): String {
    val answer = withTimeoutOrNull(PATIENCE_MS) {
      answers.onSubscription { open() }.mapNotNull { runCatching { Url(it) }.getOrNull() }.first { it.parameters["state"] == state }.parameters
    } ?: throw SetupException("Nobody signed in at Cloudflare. Try again.")
    return answer["code"] ?: throw SetupException(if (answer["error"] == "access_denied") "You didn't let the app in. Nothing was changed." else "Cloudflare refused: ${answer["error_description"] ?: answer["error"]}")
  }

  internal companion object {
    /** Coco's own at Cloudflare. It isn't a secret: every app of this kind shows it. */
    const val CLIENT = "08df6b19490a3e4d8cb3f1ff3233d93f"
    const val REDIRECT = "https://login.cocoparrot.com/cloudflare"

    /** What [CloudReturnActivity] was opened with. */
    val answers = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private const val AT = "https://dash.cloudflare.com/oauth2"
    private const val KEY = "login"
    private const val PATIENCE_MS = 10 * 60_000L

    /** What the app asks for. R2 only for files, which not everybody wants: it takes a card. */
    fun scopes(files: Boolean) = listOfNotNull("account-settings.read", "workers-scripts.edit", "d1.write", "workers-r2.write".takeIf { files }, "offline_access")
  }
}

/** The person took the app's access back, or it ended. */
class SignInAgainException(message: String = "Cloudflare wants you to sign in again.") : SetupException(message)
