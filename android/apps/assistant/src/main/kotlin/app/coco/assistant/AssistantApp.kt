package app.coco.assistant

import android.app.Application
import android.content.Context
import app.coco.assistant.account.ChatGpt
import app.coco.assistant.account.openAiClient
import app.coco.assistant.call.CallModel
import app.coco.assistant.data.AssistantSettings
import app.coco.assistant.data.History
import app.coco.assistant.quick.SpeedTest
import app.coco.assistant.voice.VoiceStore
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.auth.KeystoreTokenCipher
import app.coco.core.cloud.CocoCloud
import app.coco.core.common.CrashReporter
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.network.CocoHttp
import app.coco.core.speech.Languages
import app.coco.core.speech.PACKS
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class AssistantApp : Application() {
  /** What goes on while the app is left. A failure in it is recorded instead of taking the app down. */
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  val http by lazy { openAiClient(CocoHttp.engine()) }
  val chatGpt by lazy { ChatGpt(SharedPreferencesStore(this, "chatgpt"), KeystoreTokenCipher("chatgpt_v1"), scope, ask = CocoCloud(this)::live) }
  val settings by lazy { AssistantSettings(SharedPreferencesStore(this, "assistant")) }
  val voice by lazy { VoiceStore(this, scope, ::download) }
  val history by lazy { History(History.open(this), scope) }
  val phone by lazy { Phone(this) }
  val call by lazy { CallModel(this) }

  /** The speech model of the speed test: of the packs with English, the one that understood the owner best. */
  val languages by lazy {
    Languages(File(noBackupFilesDir, "speech"), SharedPreferencesStore(this, "speech"), scope, ::download, PACKS.filter { it.id == "en-ru-uk" }) { listOf(Locale.ENGLISH) }
  }
  val speedTest by lazy { SpeedTest(this) }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, AssistantBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    // Nobody signs in here; the shared first start asks who did.
    CocoAuth.init(this, CocoAuthConfig(app = "assistant", appName = AssistantBrand.appName, debug = BuildConfig.DEBUG))
    voice.load() // if that was interrupted
    // 190 MB of a model that is no longer used.
    scope.launch(Dispatchers.IO) { File(noBackupFilesDir, "kirinki").deleteRecursively() }
  }

  private fun download(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
    connectTimeout = 15_000
    readTimeout = 30_000
    if (responseCode != 200) throw IOException("HTTP $responseCode")
    inputStream
  }

  companion object {
    fun of(context: Context) = context.applicationContext as AssistantApp
  }
}
