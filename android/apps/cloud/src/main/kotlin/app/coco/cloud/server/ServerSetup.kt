package app.coco.cloud.server

import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Setting up can't go on, and why, in a sentence for the person. */
class SetupException(message: String) : Exception(message)

/** What is happening, in a few words for the person: "Creating the database". */
fun interface SetupProgress {
  fun now(step: String)
}

/** The server as it is on the account. [hosts]: the parts that have a domain of their own. [byScript]: someone deploys it from the sources. */
class ServerThere internal constructor(val address: String, val version: Long, private val hosts: Map<String, String>, internal val database: String, val byScript: Boolean) {
  /** Where [part] is reached (workers/coco, env.ts). */
  fun addressOf(part: String) = hosts[part]?.let { "https://$it" } ?: "$address/$part"
}

/** A session of the owner's, and whether they can also sign in with a password. */
class OwnerSession(val refreshToken: String, val hasPassword: Boolean)

/** What the server says at an address: its version, or how it failed (the HTTP status). */
sealed interface Answer {
  data class Version(val version: Long) : Answer
  data class Failed(val status: Int) : Answer
}

/**
 * Sets up Coco's server on the person's Cloudflare account [account], brings it up to date, and signs the person in. Every step can
 * be done again: a set-up that broke off is finished by the next one.
 *
 * A server that is there goes on with its database, files, secrets, settings and addresses, whoever put it there: this app or a
 * person with Wrangler.
 */
class ServerSetup(
  private val api: CloudflareApi,
  private val account: String,
  private val clock: () -> Long = System::currentTimeMillis,
  /** What answers at an address. A new one takes a few seconds; an IOException until then. */
  private val ask: suspend (String) -> Answer,
) {
  /** Null: there is none on this account. */
  suspend fun find(): ServerThere? {
    if (NAME !in api.workers(account)) return null
    val bindings = api.bindings(account, NAME)
    val vars = bindings.filter { it.text("type") == "plain_text" }.associate { it.text("name") to it.text("text") }
    val address = vars["ADDRESS"]
    val database = bindings.firstOrNull { it.text("type") == "d1" }?.let { it.text("database_id") ?: it.text("id") }
    if (address == null || database == null) throw SetupException("Your Cloudflare account has a worker called $NAME that isn't Coco's server. Nothing was changed.")
    val hosts = vars["HOSTS"].orEmpty().split(",").mapNotNull { pair -> pair.trim().lowercase().split("=").takeIf { it.size == 2 }?.let { it[0] to it[1] } }
      .distinctBy { it.first }.toMap() // a part may have several: the first is its address
    return ServerThere(address.trimEnd('/'), vars["VERSION"]?.toLongOrNull() ?: 0, hosts, database, byScript = vars["INSTALLED_BY"] == "script")
  }

  /** Sets up [bundle], or updates the server that is there to it. */
  suspend fun install(bundle: ServerBundle, progress: SetupProgress = SetupProgress {}): ServerThere {
    progress.now("Looking at your Cloudflare account")
    val server = bundle.manifest
    check(server.name == NAME)
    val there = find()
    if (there != null && server.version < there.version) throw SetupException("Your server is newer than this one. Nothing was changed.")
    if (there != null) knowsTheDatabase(server, there.database)
    val subdomain = api.subdomain(account) ?: if (there == null) "coco-${ServerKeys.bytes(4).hex()}".also { api.createSubdomain(account, it) } else null
    val own = subdomain?.let { "https://$NAME.$it.workers.dev" }
    val address = there?.address ?: own!!

    var before: Before? = null
    if (there?.version != server.version) {
      progress.now(if (there == null) "Setting up your server" else "Updating your server")
      val database = there?.database ?: api.database(account, server.database.name) ?: api.createDatabase(account, server.database.name)
      before = there?.let { Before(database, api.bookmark(account, database), api.running(account, NAME)) }
      try {
        migrate(bundle, database)
        upload(bundle, there != null, database, address)
      } catch (e: Exception) {
        if (e !is CloudflareException && e !is SetupException) throw e
        // Refused: the server before is still running and doesn't know the new tables, so the database goes back to it. (When the
        // connection broke nobody knows whether the new one runs: trying again finishes it.)
        before?.let { runCatching { api.restore(account, database, it.bookmark) } }
        throw e
      }
    }
    api.schedule(account, NAME, server.crons)
    // One with a domain of the person's own needs no second address.
    if (address == own) api.publish(account, NAME)
    progress.now("Waiting for your server to answer")
    awaitVersion(address, server.version, before)
    return checkNotNull(find())
  }

  private class Before(val database: String, val bookmark: String, val version: String?)

  /** [before]: what to go back to when the new version turns out not to work at all. */
  private suspend fun awaitVersion(address: String, version: Long, before: Before?) {
    var failed = 0
    repeat(ANSWER_TRIES) {
      val says = try {
        ask(address)
      } catch (_: IOException) {
        null
      }
      if (says == Answer.Version(version)) return
      failed = if (says is Answer.Failed && says.status >= 500) failed + 1 else 0
      if (failed >= FAILED_TRIES && before?.version != null) {
        // First the version, which would otherwise meet a database older than itself.
        val back = try {
          api.runAgain(account, NAME, before.version)
          api.restore(account, before.database, before.bookmark)
          true
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          false
        }
        throw SetupException(if (back) "The new version of your server didn't work, so the one before is back." else "The new version of your server doesn't work, and the one before couldn't be put back. Try the update again.")
      }
      delay(ANSWER_PAUSE_MS)
    }
    throw SetupException("Your server is there but doesn't answer yet. New addresses can take a few minutes: try again shortly.")
  }

  /**
   * A session of the owner's in Coco Cloud, whom it creates the first time. There is no password: who may write to the database is
   * the owner, and the server never sees more than a session like any other. (Checking a password also takes more CPU time than
   * Cloudflare's Free plan gives.)
   */
  suspend fun signIn(there: ServerThere, app: String, clientName: String): OwnerSession {
    val now = clock()
    api.query(account, there.database, "INSERT INTO auth_users (username, kind, created_at) SELECT 'owner', 'owner', CAST(? AS INTEGER) WHERE NOT EXISTS (SELECT 1 FROM auth_users WHERE kind = 'owner')", now)
    val id = ServerKeys.token(16)
    val secret = ServerKeys.token(32)
    api.query(
      account, there.database,
      """
      INSERT INTO auth_sessions (id, user_id, app, client_kind, client_name, refresh_hash, created_at, last_used_at, expires_at)
      SELECT ?1, id, ?2, 'android', ?3, ?4, CAST(?5 AS INTEGER), CAST(?5 AS INTEGER), CAST(?6 AS INTEGER) FROM auth_users WHERE kind = 'owner'
      """.trimIndent(),
      id, app, clientName, MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()).hex(), now, now + SESSION_MS,
    )
    val owner = api.query(account, there.database, "SELECT pw_hash IS NOT NULL AS has_password FROM auth_users WHERE kind = 'owner'").firstOrNull()
    return OwnerSession("crt_$id.$secret", owner?.text("has_password") == "1")
  }

  /** Gives the server a place for files: where they were before, if it had one. */
  suspend fun addFiles(buckets: List<ServerManifest.Bucket>) {
    val names = api.bindings(account, NAME).mapNotNull { b -> b.text("name")?.let { it to b } }.toMap()
    val new = buckets.filter { it.binding !in names }.map { it.copy(name = names[was(it.binding)]?.text("text") ?: it.name) }
    new.forEach { makeBucket(it) }
    if (new.isNotEmpty()) api.changeBindings(account, NAME, (names.keys - new.map { was(it.binding) }.toSet()).map(::inherit) + new.map(::bucket))
  }

  /** Takes it away again. The files stay where they are, and which place that is is remembered. */
  suspend fun removeFiles() {
    val (gone, kept) = api.bindings(account, NAME).partition { it.text("type") == "r2_bucket" }
    if (gone.isNotEmpty()) api.changeBindings(account, NAME, kept.mapNotNull { it.text("name") }.map(::inherit) + gone.map { text(was(it.text("name")!!), it.text("bucket_name").orEmpty()) })
  }

  private fun was(binding: String) = "${binding}_NAME"

  private suspend fun makeBucket(bucket: ServerManifest.Bucket) {
    try {
      if (!api.hasBucket(account, bucket.name)) api.createBucket(account, bucket.name)
    } catch (e: CloudflareException) {
      throw if (e.status == 403) SetupException("R2, Cloudflare's file storage, isn't turned on for your account. Turn it on in your Cloudflare dashboard, where it asks for a card, then try again.") else e
    }
  }

  /** The login of ChatGPT, which the server renews from then on. */
  suspend fun setChatGpt(login: String) = api.setSecret(account, NAME, "CHATGPT_LOGIN", login)

  // ---------- The steps ----------

  /** The database may be from a server newer than what its worker says. */
  private suspend fun knowsTheDatabase(server: ServerManifest, database: String) {
    val known = server.database.migrations.map { it.name }.toSet()
    api.query(account, database, MIGRATIONS)
    if (api.query(account, database, "SELECT name FROM d1_migrations").any { it.text("name") !in known }) throw SetupException("Your server's database is newer than this version. Nothing was changed.")
  }

  /** The same bookkeeping as Wrangler's, so that the person may go on by hand. */
  private suspend fun migrate(bundle: ServerBundle, database: String) {
    api.query(account, database, MIGRATIONS)
    val done = api.query(account, database, "SELECT name FROM d1_migrations").map { it.text("name") }.toSet()
    for (migration in bundle.manifest.database.migrations) {
      if (migration.name in done) continue
      val sql = bundle.read(migration.file).decodeToString().trimEnd()
      api.query(account, database, "$sql\n;\nINSERT INTO d1_migrations (name) VALUES ('${migration.name.replace("'", "''")}');")
    }
  }

  private suspend fun upload(bundle: ServerBundle, isThere: Boolean, database: String, address: String) {
    val server = bundle.manifest
    val now = if (isThere) api.bindings(account, NAME) else emptyList()
    val names = now.mapNotNull { it.text("name") }.toSet()
    val tag = if (isThere) api.workers(account)[NAME] else null
    val assets = server.assets?.takeIf { it.files.isNotEmpty() }
    val ticket = assets?.let { sendAssets(bundle, it) }
    val today = LocalDate.now().toString()
    val given = buildList {
      if ("ADDRESS" !in names) add(text("ADDRESS", address))
      add(text("VERSION", server.version.toString()))
      add(text("INSTALLED_BY", "app"))
      server.secrets.filter { it !in names }.forEach { add(buildJsonObject { put("type", "secret_text"); put("name", it); put("text", ServerKeys.secret(it, today)) }) }
      server.durableObjects.forEach { add(buildJsonObject { put("type", "durable_object_namespace"); put("name", it.binding); put("class_name", it.className) }) }
      add(buildJsonObject { put("type", "d1"); put("name", server.database.binding); put("id", database) })
      server.ai?.let { add(buildJsonObject { put("type", "ai"); put("name", it) }) }
      assets?.binding?.let { add(buildJsonObject { put("type", "assets"); put("name", it) }) }
    }
    val new = given.map { it.text("name") }.toSet()
    // Files, a queue, mail: whatever else it was given stays.
    val kept = now.filter { it.text("type") !in KEPT && it.text("name") !in new }.mapNotNull { it.text("name") }
    val metadata = buildJsonObject {
      put("main_module", server.main)
      put("compatibility_date", server.compatibilityDate)
      put("compatibility_flags", JsonArray(server.compatibilityFlags.map(::JsonPrimitive)))
      put("observability", server.observability)
      if (isThere) put("keep_bindings", JsonArray(KEPT.map(::JsonPrimitive)))
      put("bindings", JsonArray(given + kept.map(::inherit)))
      if (assets != null) put("assets", buildJsonObject { put("jwt", ticket); put("config", assets.config) })
      durableObjectMigrations(server, tag)?.let { put("migrations", it) }
    }
    api.upload(
      account, NAME,
      listOf(Part("metadata", "application/json", metadata.toString().encodeToByteArray(), null)) + server.modules.map { Part(it.name, it.type, bundle.read(it.file)) },
    )
  }

  /** The steps since [tag]. For a worker without any yet, only the classes that are left in the end. */
  private fun durableObjectMigrations(server: ServerManifest, tag: String?): JsonObject? {
    val all = server.durableObjectMigrations
    val last = all.lastOrNull()?.tag ?: return null
    if (tag == last) return null
    fun step(new: List<String>, deleted: List<String>) = buildJsonObject {
      if (new.isNotEmpty()) put("new_sqlite_classes", JsonArray(new.map(::JsonPrimitive)))
      if (deleted.isNotEmpty()) put("deleted_classes", JsonArray(deleted.map(::JsonPrimitive)))
    }
    if (tag == null) {
      val left = all.fold(emptyList<String>()) { classes, m -> classes + m.newClasses - m.deletedClasses.toSet() }
      if (left.isEmpty()) return null
      return buildJsonObject { put("new_tag", last); put("steps", JsonArray(listOf(step(left, emptyList())))) }
    }
    val since = all.drop(all.indexOfFirst { it.tag == tag } + 1)
    return buildJsonObject {
      put("old_tag", tag)
      put("new_tag", last)
      put("steps", JsonArray(since.map { step(it.newClasses, it.deletedClasses) }))
    }
  }

  private suspend fun sendAssets(bundle: ServerBundle, assets: ServerManifest.Assets): String {
    val upload = api.startAssets(account, bundle.manifest.name, assets.files)
    val ticket = upload.jwt ?: throw SetupException("Cloudflare didn't take the website's files. Try again.")
    if (upload.buckets.isEmpty()) return ticket // it has them all, and this one is the ticket to attach them
    val byHash = assets.files.associateBy { it.hash }
    var done: String? = null
    for (group in upload.buckets) {
      val parts = group.map(byHash::getValue).map {
        Part(it.hash, it.type, Base64.getEncoder().encode(bundle.read(it.file)))
      }
      api.sendAssets(account, ticket, parts)?.let { done = it }
    }
    return done ?: throw SetupException("Cloudflare didn't take the website's files. Try again.")
  }

  private fun inherit(name: String) = buildJsonObject { put("type", "inherit"); put("name", name) }

  private fun text(name: String, value: String) = buildJsonObject { put("type", "plain_text"); put("name", name); put("text", value) }

  private fun bucket(it: ServerManifest.Bucket) = buildJsonObject { put("type", "r2_bucket"); put("name", it.binding); put("bucket_name", it.name) }

  private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

  private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

  private companion object {
    /** What the worker is called. */
    const val NAME = "coco"
    val KEPT = listOf("secret_text", "plain_text")
    const val MIGRATIONS = "CREATE TABLE IF NOT EXISTS d1_migrations (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL)"
    /** As long as Coco Auth lets a session last (workers/auth, REFRESH_ABSOLUTE_MS). */
    const val SESSION_MS = 180L * 24 * 3_600_000
    const val ANSWER_TRIES = 45
    /** So many failures in a row aren't a server that is only just starting. */
    const val FAILED_TRIES = 10
    const val ANSWER_PAUSE_MS = 2_000L
  }
}
