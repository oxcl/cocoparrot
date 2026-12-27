package app.coco.core.cloud

import android.content.Context
import app.coco.core.network.CocoJson
import java.io.FileNotFoundException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A worker as scripts/bundle-server.mjs packed it into the app: what it needs, and the names of its files. */
@Serializable
data class ServerBundle(
  /** Grows with every release: a server is never replaced by an older one. */
  val version: Long,
  /** Of everything in it: the same means there is nothing to update. */
  val hash: String,
  /** "auth", "birthday", …: the folder it is in. */
  val worker: String,
  /** What it is called at Cloudflare. */
  val name: String,
  val main: String,
  val compatibilityDate: String,
  val compatibilityFlags: List<String> = emptyList(),
  val modules: List<Module>,
  /** `{auth}` and `{self}` stand for the addresses of Coco Auth and of this worker. */
  val vars: Map<String, String> = emptyMap(),
  /** Made up on the phone when the worker is set up, and never read back. */
  val secrets: List<String> = emptyList(),
  val services: List<Service> = emptyList(),
  val durableObjects: List<DurableObject> = emptyList(),
  val durableObjectMigrations: List<DurableObjectMigration> = emptyList(),
  val buckets: List<Bucket> = emptyList(),
  val crons: List<String> = emptyList(),
  val database: Database? = null,
  val assets: Assets? = null,
  /** What Workers AI is called in it. */
  val ai: String? = null,
  /** Whether it has an address. One without is only called by the others. */
  val public: Boolean = true,
) {
  @Serializable data class Module(val name: String, val type: String, val file: String)

  /** Another worker this one calls. One that isn't [required] is left out while it isn't there. */
  @Serializable data class Service(val binding: String, val service: String, val entrypoint: String? = null, val required: Boolean = false)

  @Serializable data class DurableObject(val binding: String, val className: String)

  @Serializable data class DurableObjectMigration(val tag: String, val newClasses: List<String> = emptyList(), val deletedClasses: List<String> = emptyList())

  /** Where it keeps files (R2). An [optional] one is made only when the person asks for it ([ServerSetup.keepFiles]). */
  @Serializable data class Bucket(val binding: String, val name: String, val optional: Boolean = false)

  @Serializable data class Database(val binding: String, val name: String, val migrations: List<Migration>)

  @Serializable data class Migration(val name: String, val file: String)

  @Serializable data class Assets(val binding: String? = null, val config: JsonObject, val files: List<Asset>)

  @Serializable data class Asset(val path: String, val hash: String, val size: Long, val type: String, val file: String)
}

/** Where the bundles are read from. */
fun interface BundleFiles {
  /** [path] is "auth/manifest.json", "auth/0", … */
  fun read(path: String): ByteArray

  fun bundle(worker: String): ServerBundle = CocoJson.decodeFromString(read("$worker/manifest.json").decodeToString())

  /** Null: this app doesn't bring it. */
  fun bundleOrNull(worker: String): ServerBundle? = try { bundle(worker) } catch (_: FileNotFoundException) { null }

  companion object {
    /** The ones the build put into the app (the coco.server plugin). */
    fun of(context: Context) = BundleFiles { path -> context.assets.open("server/$path").use { it.readBytes() } }
  }
}
