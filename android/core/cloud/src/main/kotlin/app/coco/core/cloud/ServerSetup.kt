package app.coco.core.cloud

import app.coco.core.auth.ServerUrls
import app.coco.core.network.CocoJson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64

/** Setting up can't go on, and why, in a sentence for the person. */
open class SetupException(message: String) : Exception(message)

/** There is a Coco on this account that was set up by hand. It is the person's to say whether the app takes it over. */
class SetUpByHandException : SetupException("Your Cloudflare account already has a Coco server that was set up by hand. Nothing was changed.")

/** Where the servers are now. */
data class ServerAddresses(val auth: String, val server: String)

/** What is happening, in a few words for the person: "Creating the database". */
fun interface SetupProgress {
  fun now(step: String)
}

/**
 * Sets up Coco Auth and an app's own worker on the person's Cloudflare account [account], brings them up to date, and
 * signs the person in. Every step can be done again: a set-up that broke off is finished by the next one.
 *
 * It only touches workers it set up itself (they carry [MARK]), and with [takeOver] also a Coco that was deployed by hand:
 * the same workers go on with their database, files, secrets and addresses, and get the mark.
 */
class ServerSetup(
  private val api: CloudflareApi,
  private val account: String,
  private val files: BundleFiles,
  private val clock: () -> Long = System::currentTimeMillis,
  private val takeOver: Boolean = false,
  /** The servers the app is signed in to: they have to be the ones on this account. */
  private val signedInTo: ServerUrls? = null,
  /** Whether the address answers yet: a new one takes a few seconds. */
  private val answers: suspend (String) -> Boolean,
) {
  /** Sets up or updates Coco Auth and [worker]. */
  suspend fun setUp(worker: String, progress: SetupProgress = SetupProgress {}): ServerAddresses = setUp(worker, withAi = false, progress)

  /** [withAi]: Coco AI too when it isn't there yet. One that is there is kept up to date by the apps that bring it. */
  private suspend fun setUp(worker: String, withAi: Boolean, progress: SetupProgress): ServerAddresses {
    progress.now("Looking at your Cloudflare account")
    val subdomain = api.subdomain(account) ?: "coco-${ServerKeys.bytes(4).hex()}".also { api.createSubdomain(account, it) }
    val existing = api.workers(account).toMutableMap()
    val bundles = listOfNotNull(files.bundle(AUTH), files.bundle(worker), files.bundleOrNull(AI)?.takeIf { withAi || it.name in existing })
    // All of them are looked at before anything is changed.
    val domains = bundles.associate { it.name to if (it.name in existing) api.domains(account, it.name) else emptyList() }
    fun addresses(name: String) = (domains.getValue(name) + "$name.$subdomain.workers.dev").map { "https://$it" }
    fun address(name: String) = addresses(name).first()
    if (signedInTo != null) {
      val here = listOf(signedInTo.authUrl, signedInTo.serverUrl).zip(bundles).all { (url, bundle) -> bundle.name in existing && url.trimEnd('/') in addresses(bundle.name) }
      if (!here) throw SetupException("The server you are signed in to, ${signedInTo.serverUrl}, isn't on this Cloudflare account. Nothing was changed.")
    }
    val states = bundles.associate { it.name to if (it.name in existing) state(it) else null }
    val due = bundles.filter { states[it.name].let { now -> now == null || (now.hash != it.hash && now.version <= it.version) } }
    for (bundle in due) if (bundle.name in existing) keepsEverything(bundle)

    val auth = address(bundles[0].name)
    for (bundle in due) {
      val now = states[bundle.name]
      val what = when (bundle.worker) {
        AUTH -> "sign-in"
        AI -> "AI"
        else -> "your data"
      }
      progress.now(if (now == null) "Setting up the server for $what" else "Updating the server for $what")
      deploy(bundle, existing, fresh = now == null, auth = auth, self = address(bundle.name), hasDomain = domains.getValue(bundle.name).isNotEmpty())
      existing[bundle.name] = bundle.durableObjectMigrations.lastOrNull()?.tag
    }
    progress.now("Connecting the servers")
    connect(existing.keys)
    progress.now("Waiting for the servers to answer")
    for (bundle in bundles.filter { it.public }) awaitAnswer(address(bundle.name))
    return ServerAddresses(auth, address(bundles[1].name))
  }

  /**
   * The servers for [worker] as they are, when all are there, whatever their version: enough to sign in at once. Null: something
   * is missing, so it is for [setUp].
   */
  suspend fun find(worker: String): ServerAddresses? = coroutineScope {
    val names = listOf(files.bundle(AUTH).name, files.bundle(worker).name)
    val subdomain = async { api.subdomain(account) }
    if (!api.workers(account).keys.containsAll(names)) return@coroutineScope null
    val marks = names.map { name -> async { api.bindings(account, name) } }
    val domains = names.map { name -> async { api.domains(account, name) } }
    if (!takeOver && marks.awaitAll().any { mark(it) == null }) throw SetUpByHandException()
    val at = subdomain.await()
    val (auth, server) = names.zip(domains.awaitAll()).map { (name, own) -> own.firstOrNull() ?: "$name.${at ?: return@coroutineScope null}.workers.dev" }
    ServerAddresses("https://$auth", "https://$server")
  }

  /** Whether the servers are older than the ones this app brings. Null: they aren't there, or were set up by hand. */
  suspend fun isOutdated(worker: String): Boolean? {
    val existing = api.workers(account).keys
    return listOfNotNull(files.bundle(AUTH), files.bundle(worker), files.bundleOrNull(AI)?.takeIf { it.name in existing }).map { bundle ->
      if (bundle.name !in existing) return null
      val now = mark(api.bindings(account, bundle.name)) ?: return null
      now.hash != bundle.hash && now.version <= bundle.version
    }.any { it }
  }

  /** Who does what the apps use AI for. */
  suspend fun ai(): AiSetting {
    if (AI_NAME !in api.workers(account)) return AiSetting()
    val vars = api.bindings(account, AI_NAME).associate { it.text("name") to it.text("text") }
    fun chosen(part: AiPart): AiChoice? = when (val url = vars[part.url]) {
      null -> null
      OFF -> AiChoice.Off
      CLOUDFLARE -> AiChoice.Cloudflare
      CHATGPT -> AiChoice.ChatGpt
      LLM -> AiChoice.Llm
      EXA -> AiChoice.Exa
      TINYFISH -> AiChoice.TinyFish
      else -> AiChoice.Own(url, vars[part.model].orEmpty())
    }
    val byHand = HAND_KEY in vars
    return AiSetting(chosen(AiPart.Text) ?: if (byHand) AiChoice.ByHand else AiChoice.Cloudflare, chosen(AiPart.Voice), byHand, LOGIN in vars, chosen(AiPart.Search), chosen(AiPart.Decide))
  }

  /**
   * Sets up Coco AI if it isn't there and tells it who does [part]. [secret]: the key where [AiChoice.hasKey], the login for
   * [AiChoice.ChatGpt]; null: the one that is there stays.
   */
  suspend fun setAi(worker: String, part: AiPart, choice: AiChoice, secret: String?, progress: SetupProgress) {
    setUp(worker, withAi = true, progress)
    progress.now("Setting up AI")
    val now = ai()
    val after = now.with(part, choice)
    val name = if (choice == AiChoice.ChatGpt) LOGIN else part.key
    val new = when (choice) {
      AiChoice.Off -> listOf(text(part.url, OFF))
      AiChoice.Cloudflare -> listOf(text(part.url, CLOUDFLARE))
      AiChoice.ChatGpt -> listOf(text(part.url, CHATGPT))
      AiChoice.Llm -> listOf(text(part.url, LLM))
      AiChoice.Exa -> listOf(text(part.url, EXA))
      AiChoice.TinyFish -> listOf(text(part.url, TINYFISH))
      AiChoice.ByHand -> emptyList()
      is AiChoice.Own -> listOf(text(part.url, choice.url), text(part.model, choice.model))
    } + listOfNotNull(secret?.takeIf { it.isNotEmpty() }?.let { buildJsonObject { put("type", "secret_text"); put("name", name); put("text", it) } })
    // What isn't named any more is gone: an old key too, and a login nobody uses.
    val gone = buildSet {
      addAll(listOf(part.url, part.model))
      if (secret != null || !choice.hasKey) add(part.key)
      if (!after.chatGpt || (choice == AiChoice.ChatGpt && secret != null)) add(LOGIN)
    }
    val kept = api.bindings(account, AI_NAME).mapNotNull { it.text("name") } - gone
    api.changeBindings(account, AI_NAME, kept.map(::inherit) + new)
  }

  private val AiPart.url get() = "${prefix}_URL"
  private val AiPart.model get() = "${prefix}_MODEL"
  private val AiPart.key get() = "${prefix}_KEY"

  /** Whether [worker] keeps files. Null: that isn't up to the person. */
  suspend fun keepsFiles(worker: String): Boolean? {
    val bundle = files.bundle(worker)
    val optional = bundle.buckets.filter { it.optional }.ifEmpty { return null }
    val names = api.bindings(account, bundle.name).map { it.text("name") }
    return optional.all { it.binding in names }
  }

  /** Gives [worker] the place for files it does without otherwise. It stays, whatever is updated later. */
  suspend fun keepFiles(worker: String, progress: SetupProgress) {
    setUp(worker, progress)
    progress.now("Turning on files")
    val bundle = files.bundle(worker)
    val names = api.bindings(account, bundle.name).mapNotNull { it.text("name") }
    val new = bundle.buckets.filter { it.binding !in names }
    new.forEach { makeBucket(it) }
    if (new.isNotEmpty()) api.changeBindings(account, bundle.name, names.map(::inherit) + new.map(::bucket))
  }

  private suspend fun makeBucket(bucket: ServerBundle.Bucket) {
    try {
      if (!api.hasBucket(account, bucket.name)) api.createBucket(account, bucket.name)
    } catch (e: CloudflareException) {
      throw if (e.status == 403) SetupException("R2, Cloudflare's file storage, isn't turned on for your account. Turn it on in your Cloudflare dashboard, where it asks for a card, then try again.") else e
    }
  }

  /**
   * A refresh token for a new session of the owner, whom it creates the first time. There is no password: who may write
   * to the database is the owner, and the server never sees more than a session like any other. (Checking a password also
   * takes more CPU time than Cloudflare's Free plan gives.)
   */
  suspend fun signIn(app: String, clientName: String): String {
    val database = api.database(account, files.bundle(AUTH).database!!.name) ?: throw SetupException("The server isn't set up yet.")
    val now = clock()
    api.query(account, database, "INSERT INTO users (username, kind, created_at) SELECT 'owner', 'owner', CAST(? AS INTEGER) WHERE NOT EXISTS (SELECT 1 FROM users WHERE kind = 'owner')", now)
    val id = ServerKeys.token(16)
    val secret = ServerKeys.token(32)
    api.query(
      account, database,
      """
      INSERT INTO sessions (id, user_id, app, client_kind, client_name, refresh_hash, created_at, last_used_at, expires_at)
      SELECT ?1, id, ?2, 'android', ?3, ?4, CAST(?5 AS INTEGER), CAST(?5 AS INTEGER), CAST(?6 AS INTEGER) FROM users WHERE kind = 'owner'
      """.trimIndent(),
      id, app, clientName, MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()).hex(), now, now + SESSION_MS,
    )
    return "crt_$id.$secret"
  }

  // ---------- One worker ----------

  private class Mark(val version: Long, val hash: String)

  private fun mark(bindings: List<JsonObject>): Mark? {
    val text = bindings.firstOrNull { it.text("name") == MARK }?.text("text") ?: return null
    val (version, hash) = text.split(" ").takeIf { it.size == 2 } ?: return null
    return Mark(version.toLongOrNull() ?: return null, hash)
  }

  private suspend fun state(bundle: ServerBundle): Mark =
    mark(api.bindings(account, bundle.name)) ?: if (takeOver) Mark(0, "") else throw SetUpByHandException()

  /**
   * Refuses to replace a worker when the new one wouldn't have everything the old one has: another database or bucket than
   * the app would give it, something the app doesn't know, or tables from a newer version.
   */
  private suspend fun keepsEverything(bundle: ServerBundle) {
    fun refuse(why: String): Nothing = throw SetupException("${bundle.name} on your Cloudflare account $why. Nothing was changed.")
    val database = bundle.database?.let { api.database(account, it.name) }
    val given = (bundle.services.map { it.binding } + bundle.durableObjects.map { it.binding } + bundle.buckets.map { it.binding } + listOfNotNull(bundle.database?.binding, bundle.ai, bundle.assets?.binding)).toSet()
    val now = api.bindings(account, bundle.name)
    for (binding in now) {
      val name = binding.text("name")
      when (binding.text("type")) {
        "plain_text", "secret_text" -> continue
        "d1" -> if ((binding.text("database_id") ?: binding.text("id")) != database) refuse("uses another database than ${bundle.database?.name}")
        "r2_bucket" -> if (bundle.buckets.none { it.binding == name && it.name == binding.text("bucket_name") }) refuse("uses another bucket for its files")
      }
      if (name !in given) refuse("has something this app doesn't know ($name). It may be newer than the app: update the app first")
    }
    if (database == null || now.none { it.text("type") == "d1" }) return
    val known = bundle.database!!.migrations.map { it.name }.toSet()
    if (api.query(account, database, "SELECT name FROM d1_migrations").any { it.text("name") !in known }) refuse("is newer than this app. Update the app first")
  }

  private suspend fun deploy(bundle: ServerBundle, existing: Map<String, String?>, fresh: Boolean, auth: String, self: String, hasDomain: Boolean) {
    bundle.services.firstOrNull { it.required && it.service !in existing }?.let { throw SetupException("${it.service} is missing.") }
    val database = bundle.database?.let { api.database(account, it.name) ?: api.createDatabase(account, it.name) }
    // Files a worker has are never taken from it, and R2 isn't asked about them: the app may have no right to it.
    val has = if (fresh) emptySet() else api.bindings(account, bundle.name).map { it.text("name") }.toSet()
    val (kept, others) = bundle.buckets.partition { it.binding in has }
    val made = others.filterNot { it.optional }.onEach { makeBucket(it) }
    val before = if (database != null && !fresh) api.bookmark(account, database) else null
    try {
      if (database != null) migrate(bundle, database)
      upload(bundle, existing, fresh, database, kept.map { inherit(it.binding) } + made.map(::bucket), auth, self)
    } catch (e: CloudflareException) {
      // Refused: the old server is still running and doesn't know the new tables, so the database goes back to it. (When
      // the connection broke nobody knows whether the new one runs: trying again finishes it.)
      if (before != null) runCatching { api.restore(account, database!!, before) }
      throw e
    }
    api.schedule(account, bundle.name, bundle.crons)
    // One with a domain of the person's own needs no second address.
    if (bundle.public && !hasDomain) api.publish(account, bundle.name)
  }

  /** The same bookkeeping as Wrangler's, so that the person may go on by hand. */
  private suspend fun migrate(bundle: ServerBundle, database: String) {
    api.query(account, database, "CREATE TABLE IF NOT EXISTS d1_migrations (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL)")
    val done = api.query(account, database, "SELECT name FROM d1_migrations").map { it.text("name") }.toSet()
    for (migration in bundle.database!!.migrations) {
      if (migration.name in done) continue
      val sql = files.read("${bundle.worker}/${migration.file}").decodeToString().trimEnd()
      api.query(account, database, "$sql\n;\nINSERT INTO d1_migrations (name) VALUES ('${migration.name.replace("'", "''")}');")
    }
  }

  private suspend fun upload(bundle: ServerBundle, existing: Map<String, String?>, fresh: Boolean, database: String?, buckets: List<JsonObject>, auth: String, self: String) {
    val assets = bundle.assets?.takeIf { it.files.isNotEmpty() }
    val ticket = assets?.let { sendAssets(bundle, it) }
    val today = LocalDate.now().toString()
    val metadata = buildJsonObject {
      put("main_module", bundle.main)
      put("compatibility_date", bundle.compatibilityDate)
      put("compatibility_flags", JsonArray(bundle.compatibilityFlags.map(::JsonPrimitive)))
      put("observability", buildJsonObject { put("enabled", true) })
      if (!fresh) put("keep_bindings", JsonArray(listOf("secret_text", "plain_text").map(::JsonPrimitive)))
      put("bindings", buildJsonArray {
        bundle.vars.forEach { (name, value) -> add(text(name, value.replace("{auth}", auth).replace("{self}", self))) }
        add(text(MARK, "${bundle.version} ${bundle.hash}"))
        add(text(WANTS, CocoJson.encodeToString(bundle.services)))
        if (fresh) bundle.secrets.forEach { add(buildJsonObject { put("type", "secret_text"); put("name", it); put("text", ServerKeys.secret(it, today)) }) }
        bundle.services.filter { it.service in existing }.forEach { add(service(it)) }
        bundle.durableObjects.forEach { add(buildJsonObject { put("type", "durable_object_namespace"); put("name", it.binding); put("class_name", it.className) }) }
        buckets.forEach(::add)
        database?.let { add(buildJsonObject { put("type", "d1"); put("name", bundle.database!!.binding); put("id", it) }) }
        bundle.ai?.let { add(buildJsonObject { put("type", "ai"); put("name", it) }) }
        assets?.binding?.let { add(buildJsonObject { put("type", "assets"); put("name", it) }) }
      })
      if (assets != null) put("assets", buildJsonObject { put("jwt", ticket); put("config", assets.config) })
      durableObjectMigrations(bundle, existing[bundle.name])?.let { put("migrations", it) }
    }
    api.upload(
      account, bundle.name,
      listOf(Part("metadata", "application/json", metadata.toString().encodeToByteArray(), null)) +
        bundle.modules.map { Part(it.name, it.type, files.read("${bundle.worker}/${it.file}")) },
    )
  }

  /** The steps since [tag]. For a worker without any yet, only the classes that are left in the end. */
  private fun durableObjectMigrations(bundle: ServerBundle, tag: String?): JsonObject? {
    val all = bundle.durableObjectMigrations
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

  private suspend fun sendAssets(bundle: ServerBundle, assets: ServerBundle.Assets): String {
    val upload = api.startAssets(account, bundle.name, assets.files)
    val ticket = upload.jwt ?: throw SetupException("Cloudflare didn't take the website's files. Try again.")
    if (upload.buckets.isEmpty()) return ticket // it has them all, and this one is the ticket to attach them
    val byHash = assets.files.associateBy { it.hash }
    var done: String? = null
    for (group in upload.buckets) {
      val parts = group.map(byHash::getValue).map {
        Part(it.hash, it.type, Base64.getEncoder().encode(files.read("${bundle.worker}/${it.file}")))
      }
      api.sendAssets(account, ticket, parts)?.let { done = it }
    }
    return done ?: throw SetupException("Cloudflare didn't take the website's files. Try again.")
  }

  // ---------- All of them ----------

  /**
   * Workers of different apps call each other (Birthday tells Calendar), and either may have been set up first: each says
   * in [WANTS] which ones it calls, and is given the ones that are there by now.
   */
  private suspend fun connect(existing: Set<String>) {
    val all = coroutineScope { existing.map { async { it to api.bindings(account, it) } }.awaitAll() }
    for ((worker, bindings) in all) {
      if (mark(bindings) == null) continue
      val names = bindings.mapNotNull { it.text("name") }.toSet()
      val wanted = CocoJson.decodeFromString<List<ServerBundle.Service>>(bindings.first { it.text("name") == WANTS }.text("text") ?: "[]")
      val new = wanted.filter { it.service in existing && it.binding !in names }
      if (new.isEmpty()) continue
      api.changeBindings(account, worker, names.map(::inherit) + new.map(::service))
    }
  }

  private suspend fun awaitAnswer(url: String) {
    repeat(ANSWER_TRIES) {
      if (answers(url)) return
      delay(ANSWER_PAUSE_MS)
    }
    throw SetupException("The new server is there but doesn't answer yet. New addresses can take a few minutes: try again shortly.")
  }

  private fun inherit(name: String) = buildJsonObject { put("type", "inherit"); put("name", name) }

  private fun text(name: String, value: String) = buildJsonObject { put("type", "plain_text"); put("name", name); put("text", value) }

  private fun bucket(it: ServerBundle.Bucket) = buildJsonObject { put("type", "r2_bucket"); put("name", it.binding); put("bucket_name", it.name) }

  private fun service(it: ServerBundle.Service) = buildJsonObject {
    put("type", "service")
    put("name", it.binding)
    put("service", it.service)
    it.entrypoint?.let { e -> put("entrypoint", e) }
  }

  private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

  private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

  private companion object {
    const val AUTH = "auth"
    const val AI = "ai"
    const val AI_NAME = "coco-ai"

    // What Coco AI reads (workers/ai, llm.ts, transcribe.ts and web.ts), besides the settings of each AiPart.
    const val LOGIN = "CHATGPT_LOGIN"
    const val OFF = "off"
    const val CLOUDFLARE = "cloudflare"
    const val CHATGPT = "chatgpt"
    const val LLM = "llm"
    const val EXA = "exa"
    const val TINYFISH = "tinyfish"
    /** A key of OpenCode Go that somebody put on the server. */
    const val HAND_KEY = "OPENCODE_API_KEY"

    /** "<version> <hash>" of the bundle a worker was made from. */
    const val MARK = "COCO_BUNDLE"
    const val WANTS = "COCO_WANTS"
    /** As long as Coco Auth lets a session last (workers/auth, REFRESH_ABSOLUTE_MS). */
    const val SESSION_MS = 180L * 24 * 3_600_000
    const val ANSWER_TRIES = 45
    const val ANSWER_PAUSE_MS = 2_000L
  }
}
