package app.coco.birthday

import android.app.Application
import android.content.Context
import app.coco.birthday.data.AppData
import app.coco.birthday.data.BirthdayApi
import app.coco.birthday.data.Birthdays
import app.coco.birthday.data.RefreshWorker
import app.coco.birthday.ui.CALENDAR_APP
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.auth.PhoneApps
import app.coco.core.common.CrashReporter
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The app id of Coco Auth sessions. */
const val APP_ID = "birthday"

class BirthdayApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app: the cached list. */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "birthdays") }

  val api: BirthdayApi by lazy { BirthdayApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  val birthdays: Birthdays by lazy { Birthdays(kv) { api } }
  val data: AppData by lazy { AppData(birthdays, api, scope, { CocoAuth.account.servers.serverUrl }) { PhoneApps(this).state(CALENDAR_APP, CocoAuth.account) } }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, BirthdayBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = BirthdayBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    RefreshWorker.schedule(this)
    scope.launch {
      account.state.collect {
        if (it is AccountState.SignedOut) birthdays.clear()
        // Every start and every sign-in: "today" is this phone's.
        if (it is AccountState.SignedIn) runCatching { data.keepTimeZone() }
      }
    }
  }

  companion object {
    fun of(context: Context): BirthdayApp = context.applicationContext as BirthdayApp
  }
}
