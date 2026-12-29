package app.coco.core.update

import android.content.Context
import android.content.pm.ApplicationInfo
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.CocoHttp
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.get
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/** A build of this app that is newer than the one that runs. */
data class NewVersion(val name: String, val download: String)

/**
 * Looks on GitHub, at most once a day, for a newer build of the app [release] (the name of its release there). What it
 * found is remembered, so that it is said offline too. Null [installed]: the app doesn't look (a store does, or it is a test build).
 */
class Releases internal constructor(
  private val release: String,
  private val installed: Long?,
  private val kv: KeyValueStore,
  private val engine: HttpClientEngine,
  private val now: () -> Long = System::currentTimeMillis,
  /** Where the newest one is got: a store's page about the app when a store installed it. */
  val download: String = "https://github.com/$REPO/releases/download/$release/coco-$release.apk",
) {
  @Serializable private data class Release(val name: String = "")

  /** The person can turn it off. */
  var looks: Boolean
    get() = kv.getString(OFF) == null
    set(value) = if (value) kv.remove(OFF) else kv.putString(OFF, "1")

  val canLook get() = installed != null

  /** What is known, without asking anyone. */
  fun known(): NewVersion? {
    val newest = kv.getString(NEWEST)?.toLongOrNull() ?: return null
    if (installed == null || !looks || newest <= installed) return null
    return NewVersion("0.1.$newest", download)
  }

  suspend fun look(): NewVersion? {
    if (installed == null || !looks) return null
    if (now() - (kv.getString(LOOKED)?.toLongOrNull() ?: 0) >= DAY) {
      try {
        val found = CocoHttp.client("https://api.github.com", engine).use { it.get("repos/$REPO/releases/tags/$release").body<Release>() }
        // "Coco Birthday 0.1.970573"
        VERSION.find(found.name)?.let { kv.putString(NEWEST, it.groupValues[1]) }
        kv.putString(LOOKED, now().toString())
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Offline, or GitHub has had enough of this address: the next start asks again.
      }
    }
    return known()
  }

  /** Whether to ask about it at the start: once a week at most, as there can be several builds a day. */
  fun takeTurnToAsk(): Boolean {
    if (now() - (kv.getString(ASKED)?.toLongOrNull() ?: 0) < 7 * DAY) return false
    kv.putString(ASKED, now().toString())
    return true
  }

  companion object {
    private const val REPO = "oxcl/cocoparrot"
    private const val DAY = 86_400_000L
    private const val OFF = "off"
    private const val NEWEST = "newest"
    private const val LOOKED = "looked"
    private const val ASKED = "asked"
    private val VERSION = Regex("""0\.1\.(\d+)$""")

    /** Shops and tools that bring updates themselves. */
    private val STORES = setOf(
      "com.android.vending", "org.fdroid.fdroid", "org.fdroid.basic", "com.looker.droidify", "com.machiav3lli.fdroid", "com.aurora.store", "dev.imranr.obtainium", "app.accrescent.client",
    )

    /** com.cocoparrot.birthday; Mail is com.cocoparrot.cocomail. */
    internal fun releaseOf(packageName: String) = packageName.substringAfterLast('.').removePrefix("coco")

    fun of(context: Context): Releases {
      val app = context.applicationContext
      val info = app.packageManager.getPackageInfo(app.packageName, 0)
      val test = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
      val release = releaseOf(app.packageName)
      val kv = SharedPreferencesStore(app, "coco_update")
      if (installer(app) in STORES) return Releases(release, null, kv, CocoHttp.engine(), download = "market://details?id=${app.packageName}")
      return Releases(release, info.longVersionCode.takeIf { !test }, kv, CocoHttp.engine())
    }

    @Suppress("DEPRECATION")
    private fun installer(context: Context): String? = runCatching {
      if (android.os.Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
      else context.packageManager.getInstallerPackageName(context.packageName)
    }.getOrNull()
  }
}
