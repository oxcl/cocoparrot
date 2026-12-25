package app.coco.assistant

import android.app.Application
import android.content.Context
import android.util.Log
import app.coco.assistant.call.CallModel
import app.coco.assistant.data.AssistantApi
import app.coco.assistant.data.AssistantSettings
import app.coco.assistant.data.CallEvent
import app.coco.assistant.instant.Learned
import app.coco.assistant.instant.SpeechModels
import app.coco.assistant.screen.Floating
import app.coco.assistant.screen.Screen
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.File

class AssistantApp : Application() {
  val api: AssistantApi by lazy { AssistantApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  private val store by lazy { SharedPreferencesStore(this, "assistant") }
  val settings: AssistantSettings by lazy { AssistantSettings(store) }
  val learned: Learned by lazy { Learned(store) }
  val speech: SpeechModels by lazy { SpeechModels(File(noBackupFilesDir, "speech"), CoroutineScope(SupervisorJob()), api::speechModel) }

  val screen by lazy { Screen(this) }
  val phone by lazy { Phone(this, screen) }

  /** The one conversation by voice. It lasts beyond the card that began it. */
  val call by lazy { CallModel(this) }

  /** The bar of an answer in writing that works on while the app isn't in sight. */
  val writing = MutableStateFlow<Floating?>(null)

  /** What to show over other apps. */
  val floating: StateFlow<Floating?> by lazy { combine(call.floating, writing) { voice, chat -> voice ?: chat }.stateIn(MainScope(), SharingStarted.Eagerly, null) }

  /** Has the server keep what the screen shows after an action, for the history, where the model hasn't asked for a picture itself. */
  suspend fun keepPicture(event: CallEvent.Do, outcome: Phone.Outcome) {
    if (outcome.picture != null) return
    try {
      phone.pictureAfter(event.action)?.let { api.addPicture(event.id, it) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Coco", "The picture wasn't kept", e)
    }
  }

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
