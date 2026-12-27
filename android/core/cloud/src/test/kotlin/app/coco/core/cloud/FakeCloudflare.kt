package app.coco.core.cloud

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.FileNotFoundException

/** A Cloudflare account in memory, and an app's bundle for it. Forty x are a token it doesn't accept. */
class FakeCloudflare {
  /** Workers at the made-up Cloudflare, with the text of their settings. */
  val workers = mutableMapOf<String, String>()
  val changes = mutableListOf<String>()
  val uploads = mutableMapOf<String, String>()
  /** The last change of each worker's settings. */
  val settings = mutableMapOf<String, String>()
  var refuseUpload = false
  /** Domains of the person's own, by worker. */
  val domains = mutableMapOf<String, String>()
  /** The migrations every database has had. */
  var migrated = listOf<String>()
  val queries = mutableListOf<String>()
  /** R2 of the account. Null: it isn't turned on. */
  var buckets: MutableSet<String>? = mutableSetOf()
  /** What is asked of R2, looking included. */
  val askedR2 = mutableListOf<String>()
  var accounts = """{"id":"acc","name":"Mine"}"""

  val engine = MockEngine { req ->
    val path = req.url.encodedPath.removePrefix("/client/v4/").removePrefix("accounts/acc/")
    val body = req.body.toByteArray().decodeToString()
    if (req.method != HttpMethod.Get) changes += "${req.method.value} $path"
    if (path.endsWith("/query")) queries += body
    fun ok(result: String) = respond("""{"success":true,"errors":[],"result":$result}""")
    when {
      req.headers["Authorization"] == "Bearer ${"x".repeat(40)}" -> respond("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}""", HttpStatusCode.Forbidden)
      path == "accounts" -> ok("[$accounts]")
      path.startsWith("r2/") && buckets == null -> respond("""{"success":false,"errors":[{"code":10042,"message":"Please enable R2"}]}""", HttpStatusCode.Forbidden).also { askedR2 += path }
      path == "r2/buckets" -> ok("{}").also { askedR2 += path; buckets!! += "coco-jobs" }
      path.startsWith("r2/") -> (if (path.substringAfterLast('/') in buckets!!) ok("{}") else respond("""{"success":false,"errors":[{"code":10006,"message":"No bucket"}]}""", HttpStatusCode.NotFound)).also { askedR2 += path }
      path == "workers/subdomain" -> ok("""{"subdomain":"me"}""")
      path == "workers/scripts" -> ok(workers.keys.joinToString(",", "[", "]") { """{"id":"$it"}""" })
      path == "workers/domains" -> ok(domains.filterKeys { it == req.url.parameters["service"] }.entries.joinToString(",", "[", "]") { """{"hostname":"${it.value}","service":"${it.key}"}""" })
      path.endsWith("/settings") && req.method == HttpMethod.Patch -> ok("{}").also { settings[path.split("/")[2]] = body }
      path.endsWith("/settings") -> ok("""{"bindings":${workers[path.split("/")[2]] ?: "[]"}}""")
      path == "d1/database" && req.method == HttpMethod.Get -> ok("""[{"uuid":"db","name":"${req.url.parameters["name"]}"}]""")
      path.endsWith("time_travel/bookmark") -> ok("""{"bookmark":"before"}""")
      path.endsWith("/query") -> ok("""[{"results":[${if ("SELECT name FROM d1_migrations" in body) migrated.joinToString(",") { """{"name":"$it"}""" } else ""}]}]""")
      path.startsWith("workers/scripts/") && path.count { it == '/' } == 2 ->
        if (refuseUpload) respond("""{"success":false,"errors":[{"code":10021,"message":"No"}]}""", HttpStatusCode.BadRequest)
        else ok("{}").also { uploads[path.split("/")[2]] = body }
      else -> ok("{}")
    }
  }

  private fun bundle(worker: String, version: Long, services: String = "", buckets: String = "") = """
    {"version":$version,"hash":"$worker$version","worker":"$worker","name":"coco-$worker","main":"index.js","compatibilityDate":"2026-12-01",
     "modules":[{"name":"index.js","type":"application/javascript+module","file":"0"}],"vars":{"AT":"{auth} {self}"},
     "secrets":${if (worker == "auth") """["PASSWORD_PEPPER"]""" else "[]"},"services":[$services],"buckets":[$buckets],
     ${if (worker == "ai") """"ai":"AI","public":false,""" else ""}
     "database":{"binding":"DB","name":"coco-$worker","migrations":[{"name":"1.sql","file":"0"}]}}"""

  private val calls = """{"binding":"AUTH","service":"coco-auth","required":true},{"binding":"CALENDAR","service":"coco-calendar"}"""

  fun files(version: Long = 2, ai: Boolean = true) = BundleFiles { path ->
    when (path) {
      "auth/manifest.json" -> bundle("auth", version).encodeToByteArray()
      "birthday/manifest.json" -> bundle("birthday", version, calls).encodeToByteArray()
      "push/manifest.json" -> bundle("push", version, calls).encodeToByteArray()
      "mail/manifest.json" -> bundle("mail", version, """$calls,{"binding":"AI","service":"coco-ai"}""").encodeToByteArray()
      "jobs/manifest.json" -> bundle("jobs", version, calls, """{"binding":"FILES","name":"coco-jobs","optional":true}""").encodeToByteArray()
      "ai/manifest.json" -> if (!ai) throw FileNotFoundException(path) else bundle("ai", version).encodeToByteArray()
      else -> "code".encodeToByteArray()
    }
  }
}
