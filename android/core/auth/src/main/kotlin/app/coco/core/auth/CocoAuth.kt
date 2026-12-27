package app.coco.core.auth

import android.content.Context
import android.os.Build
import app.coco.core.common.SharedPreferencesStore

/** How an app uses Coco Auth. */
data class CocoAuthConfig(
  /** "mail", "messenger", …: the app sessions are opened for. */
  val app: String,
  /** Shown to people ("Coco Mail"). */
  val appName: String,
  /** Debug builds may use http://10.0.2.2 / http://localhost. */
  val debug: Boolean,
)

/** The process-wide [CocoAccount]. Call [init] in Application.onCreate. */
object CocoAuth {
  @Volatile private var instance: CocoAccount? = null
  lateinit var config: CocoAuthConfig
    private set

  val account: CocoAccount get() = instance ?: error("CocoAuth.init wasn't called in Application.onCreate")

  @Synchronized
  fun init(context: Context, config: CocoAuthConfig): CocoAccount {
    instance?.let { return it }
    this.config = config
    val store = SecureTokenStore(SharedPreferencesStore(context, SecureTokenStore.PREFS_FILE), KeystoreTokenCipher())
    return CocoAccount(
      store = store,
      app = config.app,
      clientName = "${Build.MANUFACTURER} ${Build.MODEL} (${config.appName})",
      allowLocalHttp = config.debug,
    ).also { instance = it }
  }
}
