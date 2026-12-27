package app.coco.core.cloud

import app.coco.core.auth.SealedStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.parseQueryString
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/** Cloudflare's sign-in page and a person in front of it, who lets the app in at once. What renews a sign-in works one time. */
class FakeLogin : CloudBrowser {
  var refuses = false
  var takenBack = false
  var access = "good"
  var now = 1_000_000L
  var opened = 0
  var closed = 0
  val asked = mutableListOf<Url>()
  val revoked = mutableListOf<String>()
  private var refresh = 0
  private var challenge = ""
  private val port = ServerSocket(0).use { it.localPort }

  private val engine = MockEngine { req ->
    val form = parseQueryString(req.body.toByteArray().decodeToString())
    fun no() = respond("""{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
    fun yes() = respond("""{"access_token":"$access","refresh_token":"r${++refresh}","expires_in":3600}""")
    when {
      form["client_id"] != "coco" -> no()
      req.url.encodedPath == "/oauth2/revoke" -> respond("").also { revoked += form["token"]!! }
      form["grant_type"] == "authorization_code" -> {
        val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(form["code_verifier"]!!.encodeToByteArray()))
        if (form["code"] == "c" && proof == challenge && form["redirect_uri"] == "http://127.0.0.1:$port/cloudflare") yes() else no()
      }
      takenBack || form["refresh_token"] != "r$refresh" -> no()
      else -> yes()
    }
  }

  internal fun login(store: SealedStore) = CloudLogin(store, engine, "coco", port) { now }

  override fun open(url: String) {
    opened++
    val at = Url(url).also { asked += it }
    challenge = at.parameters["code_challenge"]!!
    val back = at.parameters["redirect_uri"]!!
    thread {
      get("$back?code=evil&state=guessed") // another app on the phone
      get("$back?${if (refuses) "error=access_denied" else "code=c"}&state=${at.parameters["state"]}")
    }
  }

  override fun close() {
    closed++
  }

  private fun get(url: String) = runCatching { (URI(url).toURL().openConnection() as HttpURLConnection).run { connectTimeout = 2_000; readTimeout = 2_000; responseCode } }
}
