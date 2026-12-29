package app.coco.cloud.server

import app.coco.core.network.CocoJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** The server as scripts/bundle-server.mjs packed it: what it needs, and which of its files is what (each `file` is a place among [files]). */
@Serializable
data class ServerManifest(
  /** Grows with every release: a server is never replaced by an older one. */
  val version: Long,
  /** What it is called at Cloudflare. */
  val name: String,
  val main: String,
  val compatibilityDate: String,
  val compatibilityFlags: List<String> = emptyList(),
  val observability: JsonObject = JsonObject(emptyMap()),
  val modules: List<Module>,
  /** Made up on the phone when the server is set up, and never read back. */
  val secrets: List<String> = emptyList(),
  val durableObjects: List<DurableObject> = emptyList(),
  val durableObjectMigrations: List<DurableObjectMigration> = emptyList(),
  /** For files, made only when the person asks for them ([ServerSetup.addFiles]). */
  val buckets: List<Bucket> = emptyList(),
  val crons: List<String> = emptyList(),
  val database: Database,
  val assets: Assets? = null,
  /** What Workers AI is called in it. */
  val ai: String? = null,
  /** How long each file is, in the order they are in. */
  val files: List<Int>,
) {
  @Serializable data class Module(val name: String, val type: String, val file: Int)

  @Serializable data class DurableObject(val binding: String, val className: String)

  @Serializable data class DurableObjectMigration(val tag: String, val newClasses: List<String> = emptyList(), val deletedClasses: List<String> = emptyList())

  @Serializable data class Bucket(val binding: String, val name: String)

  @Serializable data class Database(val binding: String, val name: String, val migrations: List<Migration>)

  @Serializable data class Migration(val name: String, val file: Int)

  @Serializable data class Assets(val binding: String? = null, val config: JsonObject, val files: List<Asset>)

  @Serializable data class Asset(val path: String, val hash: String, val size: Long, val type: String, val file: Int)
}

/** A release of the server, whose signature was right. */
class ServerBundle private constructor(val manifest: ServerManifest, private val bytes: ByteArray, start: Int) {
  private val starts = manifest.files.runningFold(start, Int::plus)

  init {
    if (starts.last() != bytes.size) throw SetupException(BROKEN)
  }

  fun read(file: Int): ByteArray = bytes.copyOfRange(starts[file], starts[file + 1])

  companion object {
    private const val BROKEN = "What was downloaded isn't a server from the makers of Coco Cloud. Nothing was changed."

    /**
     * Checks who it is from, and only then opens it. [release]: the length of the signature in four bytes, the signature, and what is
     * signed: a gzip of the length of the manifest, the manifest, and the files.
     */
    fun open(release: ByteArray, from: PublicKey = MAKERS): ServerBundle {
      val length = release.lengthAt(0)
      val signed = 4 + length
      val genuine = signed < release.size && runCatching {
        Signature.getInstance("SHA256withRSA").run {
          initVerify(from)
          update(release, signed, release.size - signed)
          verify(release, 4, length)
        }
      }.getOrDefault(false)
      if (!genuine) throw SetupException(BROKEN)
      val bytes = GZIPInputStream(release.inputStream(signed, release.size - signed)).use { it.readBytes() }
      val start = 4 + bytes.lengthAt(0)
      return ServerBundle(CocoJson.decodeFromString(bytes.decodeToString(4, start)), bytes, start)
    }

    private fun ByteArray.lengthAt(at: Int) = (if (size >= at + 4) ByteBuffer.wrap(this, at, 4).int else -1).also { if (it < 0) throw SetupException(BROKEN) }

    /** The key that every Coco app is signed with (android/coco.keystore): its public half. */
    private val MAKERS: PublicKey by lazy {
      val key = listOf(
        "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEA7vGwTHS+vToPI8a7os+p+uflvvulYDSG7MXfvVm7uByuMZ2QptSl6SmdLJvGHizXrnDk6tZ/3AMX",
        "iDlqqGjzlCIacPGHX3xx2LwuRZjqifanHfbMwArpTEN/dWZJTnbSwJTjqYEHTyIsHsSajXT2u7zY5qZS4kcZnZ+VDMJXKOZ/DJ9Scdi9fmjvdwF+70O85Ddc",
        "cRmeu2zu3LH0yq9RyN/uG5sEUEqrnUaS1PYdlZnxj6uCjZkBUPU9XEL0n0XHh5LlOcKoZ6Eiwg1fVe4dbY53X+Z/AuRfTc/YNvOl/198BlHpLVBz9hgmSWXj",
        "VGA4HwRWKdd//LOYThTcN5/Y3UDanyJy/Bj1FaMYqNsKi/4GcSKPjho8DwbWDBL1c8Ky1QjTn6srW8w7gRCw65IsoSnf5UkWtrZqakkZg0Zxrbm5Is9vQiQr",
        "5MBqsDTfElqEbJy6nCpfVryYY6CM0OZL9HxrMChenEliWnt0MJI2GGxqktIV9p3lLQy04UoamnDEFs0FKFUJkP2zXiqQ1oyTITm+s3h9XtXc4R2m/bf3NEgl",
        "U0xYCfc7481Hp3E7R0s4K2BLAzrSICaYg8VpUSNaGwWyAS3BMzck3E1/1lovC/cGFnU67kNAaiJargW3nrqZRKPI1tCR3QPm8E9kQqzmmIHRfhLxmAzXy1Ee",
        "WW6Wsq0CAwEAAQ==",
      ).joinToString("")
      KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
    }
  }
}

/** Where the server's releases come from. */
interface ServerReleases {
  /** The version of the newest one. */
  suspend fun newest(): Long

  suspend fun download(): ServerBundle

  companion object {
    fun onGitHub(engine: HttpClientEngine = OkHttp.create()) = object : ServerReleases {
      // GitHub sends the download on to another address, which CocoHttp's clients don't follow.
      private val http = HttpClient(engine) {
        expectSuccess = false
        install(HttpTimeout) {
          requestTimeoutMillis = 180_000
          connectTimeoutMillis = 15_000
        }
      }

      override suspend fun newest() = get("coco-server.version").bodyAsText().trim().toLongOrNull() ?: throw SetupException(NOT_THERE)

      override suspend fun download() = ServerBundle.open(get("coco-server.bin").body())

      private suspend fun get(file: String) = http.get("$AT/$file").also { if (!it.status.isSuccess()) throw SetupException(NOT_THERE) }
    }

    private const val AT = "https://github.com/oxcl/cocoparrot/releases/download/server"
    private const val NOT_THERE = "The server can't be downloaded right now. Try again later."
  }
}
