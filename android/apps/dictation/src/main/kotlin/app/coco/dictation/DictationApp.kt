package app.coco.dictation

import android.app.Application
import android.content.Context
import android.os.LocaleList
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.SharedPreferencesStore
import app.coco.dictation.engine.Languages
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class DictationApp : Application() {
  /** Downloads go on while the app is left. A failure in one is recorded instead of taking the app down. */
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  val languages: Languages by lazy {
    Languages(File(filesDir, "languages"), SharedPreferencesStore(getSharedPreferences("languages", MODE_PRIVATE)), scope, ::download) {
      LocaleList.getDefault().let { list -> List(list.size()) { list[it] } }
    }
  }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    CrashReporter.install(base, DictationBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    // Nobody signs in here; the shared first start asks who did.
    CocoAuth.init(this, CocoAuthConfig(app = "dictation", appName = DictationBrand.appName, debug = BuildConfig.DEBUG))
  }

  private fun download(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
    connectTimeout = 15_000
    readTimeout = 30_000
    if (responseCode != 200) throw IOException("HTTP $responseCode")
    inputStream
  }

  companion object {
    fun of(context: Context) = context.applicationContext as DictationApp
  }
}
