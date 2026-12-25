package app.coco.assistant

import android.app.Application
import android.content.Context
import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.AssistantSettings
import app.coco.assistant.instant.Learned
import app.coco.assistant.instant.SpeechModels
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.io.File

class AssistantApp : Application() {
  val api: AssistantApi by lazy { AssistantApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  private val store by lazy { SharedPreferencesStore(this, "assistant") }
  val settings: AssistantSettings by lazy { AssistantSettings(store) }
  val learned: Learned by lazy { Learned(store) }
  val speech: SpeechModels by lazy { SpeechModels(File(noBackupFilesDir, "speech"), CoroutineScope(SupervisorJob()), api::speechModel) }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, AssistantBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    CocoAuth.init(
      this,
      CocoAuthConfig(
        app = "assistant",
        appName = AssistantBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
  }
}
