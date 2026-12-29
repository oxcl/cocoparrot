package app.coco.cloud.server

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.GZIPOutputStream

/** A Cloudflare account in memory, that has a server ([bindings]) or not. Forty x are a token it doesn't accept. */
class FakeCloudflare {
  /** What the worker `coco` is bound to. Null: there is none. */
  var bindings: String? = null
  /** Of its Durable Objects. */
  var tag: String? = null
  val changes = mutableListOf<String>()
  /** The last upload of the worker, and the last change of its settings. */
  var upload = ""
  var settings = ""
  var refuseUpload = false
  var losesFiles = false
  /** The migrations its database has had. */
  var migrated = listOf<String>()
  val queries = mutableListOf<String>()
  /** R2 of the account. Null: it isn't turned on. */
  var buckets: MutableSet<String>? = mutableSetOf()
  val databases = mutableSetOf<String>()
  var hasPassword = false

  val answer: MockRequestHandler = { req ->
    val path = req.url.encodedPath.removePrefix("/client/v4/").removePrefix("accounts/acc/")
    val body = req.body.toByteArray().decodeToString()
    if (path.endsWith("/query")) queries += body else if (req.method != HttpMethod.Get) changes += "${req.method.value} $path"
    fun ok(result: String) = respond("""{"success":true,"errors":[],"result":$result}""")
    fun no(status: HttpStatusCode, code: Int) = respond("""{"success":false,"errors":[{"code":$code,"message":"No"}]}""", status)
    when {
      req.headers["Authorization"] == "Bearer ${"x".repeat(40)}" -> no(HttpStatusCode.Forbidden, 10000)
      path.startsWith("r2/") && buckets == null -> no(HttpStatusCode.Forbidden, 10042)
      path == "r2/buckets" -> ok("{}").also { buckets!! += Regex(""""name":"([^"]+)"""").find(body)!!.groupValues[1] }
      path.startsWith("r2/") -> if (path.substringAfterLast('/') in buckets!!) ok("{}") else no(HttpStatusCode.NotFound, 10006)
      path == "workers/subdomain" -> ok("""{"subdomain":"me"}""")
      path == "workers/scripts" -> ok(if (bindings == null) "[]" else """[{"id":"coco","migration_tag":${tag?.let { "\"$it\"" }}}]""")
      path == "workers/scripts/coco/settings" && req.method == HttpMethod.Patch -> ok("{}").also { settings = body }
      path == "workers/scripts/coco/settings" -> ok("""{"bindings":$bindings}""")
      path == "workers/scripts/coco/deployments" && req.method == HttpMethod.Get -> ok("""{"deployments":[{"versions":[{"version_id":"v-old","percentage":100}]}]}""")
      path.endsWith("/assets-upload-session") -> ok("""{"jwt":"ticket","buckets":[["h"]]}""")
      path == "workers/assets/upload" -> ok("""{"jwt":${if (losesFiles) "null" else "\"done\""}}""")
      path == "d1/database" && req.method == HttpMethod.Get -> ok(databases.joinToString(",", "[", "]") { """{"uuid":"id-of-$it","name":"$it"}""" })
      path == "d1/database" -> ok("""{"uuid":"id-of-coco"}""").also { databases += "coco" }
      path.endsWith("time_travel/bookmark") -> ok("""{"bookmark":"before"}""")
      path.endsWith("/query") -> ok(
        """[{"results":[${
          when {
            "SELECT name FROM d1_migrations" in body -> migrated.names()
            "has_password" in body -> """{"has_password":${if (hasPassword) 1 else 0}}"""
            else -> ""
          }
        }]}]""",
      )
      path == "workers/scripts/coco" && refuseUpload -> no(HttpStatusCode.BadRequest, 10021)
      path == "workers/scripts/coco" -> ok("{}").also {
        upload = body
        if (bindings == null) bindings = """[{"type":"plain_text","name":"ADDRESS","text":"https://coco.me.workers.dev"},{"type":"d1","name":"DB","id":"id-of-coco"}]"""
      }
      else -> ok("{}")
    }
  }
  val engine = MockEngine(answer)

  private fun List<String>.names() = joinToString(",") { """{"name":"$it"}""" }

  companion object {
    /** A Coco deployed with Wrangler: domains of the person's own, files, a queue, a key of theirs. */
    const val BY_HAND = """[
      {"type":"plain_text","name":"ADDRESS","text":"https://coco.me.example"},{"type":"plain_text","name":"HOSTS","text":"mail=mail.me.example,auth=auth.me.example,push=push.me.example,push=old.me.example"},
      {"type":"plain_text","name":"VERSION","text":"1"},{"type":"plain_text","name":"INSTALLED_BY","text":"script"},
      {"type":"secret_text","name":"AUTH_SIGNING_KEYS"},{"type":"secret_text","name":"PASSWORD_PEPPER"},{"type":"secret_text","name":"GOOGLE_CLIENT_SECRET"},
      {"type":"d1","name":"DB","id":"mine"},{"type":"ai","name":"AI"},{"type":"durable_object_namespace","name":"RUNNER","class_name":"Runner"},
      {"type":"r2_bucket","name":"JOBS_FILES","bucket_name":"my-files"},{"type":"send_email","name":"EMAIL"},{"type":"queue","name":"SENT","queue_name":"sent"}]"""
  }
}

/** Releases of a server, signed with a key that was made up for the test. */
object MadeUpRelease {
  val keys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

  /** As scripts/bundle-server.mjs and android/signing/SignServer.java write it. */
  fun of(version: Long, by: KeyPair = keys): ByteArray {
    val files = listOf("code", "CREATE TABLE a (b);", "CREATE TABLE c (d);", "<html>").map { it.encodeToByteArray() }
    val manifest = """{"version":$version,"name":"coco","main":"index.js","compatibilityDate":"2026-12-01","compatibilityFlags":["nodejs_compat"],
      "observability":{"enabled":true,"logs":{"invocation_logs":false}},"modules":[{"name":"index.js","type":"application/javascript+module","file":0}],
      "secrets":["AUTH_SIGNING_KEYS","PASSWORD_PEPPER","SEALING_KEY","SETTINGS_KEY","TOKEN_ENC_KEY","SESSION_SECRET"],
      "durableObjects":[{"binding":"RUNNER","className":"Runner"}],"durableObjectMigrations":[{"tag":"v1","newClasses":["Runner"]}],
      "buckets":[{"binding":"JOBS_FILES","name":"coco-jobs"},{"binding":"MAIL_IMAGES","name":"coco-mail-images"}],"crons":["* * * * *"],
      "database":{"binding":"DB","name":"coco","migrations":[{"name":"1.sql","file":1},{"name":"2.sql","file":2}]},"ai":"AI",
      "assets":{"binding":"ASSETS","config":{"run_worker_first":true},"files":[{"path":"/a.html","hash":"h","size":6,"type":"text/html","file":3}]},
      "files":[${files.joinToString(",") { "${it.size}" }}]}""".encodeToByteArray()
    val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(manifest.size.bytes()); it.write(manifest); files.forEach(it::write) } }.toByteArray()
    val signature = Signature.getInstance("SHA256withRSA").run { initSign(by.private); update(packed); sign() }
    return signature.size.bytes() + signature + packed
  }

  private fun Int.bytes() = ByteBuffer.allocate(4).putInt(this).array()

  fun bundle(version: Long = 2) = ServerBundle.open(of(version), keys.public)
}
