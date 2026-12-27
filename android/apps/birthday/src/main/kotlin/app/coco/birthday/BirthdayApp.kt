package app.coco.birthday

import android.app.Application
import android.content.Context
import app.coco.birthday.data.AppData
import app.coco.birthday.data.BirthdayApi
import app.coco.birthday.data.Birthdays
import app.coco.birthday.data.DateReminders
import app.coco.birthday.data.LocalDb
import app.coco.birthday.data.SyncWorker
import app.coco.core.cloud.CloudSync
import app.coco.core.handover.HubReminders
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.auth.PhoneAppState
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

/** Coco Calendar, which gets the dates through the servers and has them rung. */
private const val CALENDAR_APP = "com.cocoparrot.calendar"

class BirthdayApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app: when to be reminded, and whose the data is. */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "birthdays") }

  val api: BirthdayApi by lazy { BirthdayApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }
  val birthdays: Birthdays by lazy { Birthdays({ LocalDb.open(this) }, kv, onChange = ::changed) }
  val data: AppData by lazy { AppData(birthdays, scope, { CocoAuth.account.servers.serverUrl }, CloudSync.shared, ::sync, ::signOut) }

  /** What tells the accounts of all servers apart. */
  fun accountKey(): String? = CocoAuth.account.user?.let { "${CocoAuth.account.servers.authUrl}#${it.id}" }

  private fun changed() {
    if (CocoAuth.account.isSignedIn) SyncWorker.request(this)
    HubReminders.requestPublish()
  }

  /** Nothing without an account. */
  private suspend fun sync() {
    val user = CocoAuth.account.user ?: return
    birthdays.sync(api, accountKey()!!, user.username)
    HubReminders.publish()
  }

  /** The person signed out; what is on the phone stays unless they remove it. */
  private suspend fun signOut(remove: Boolean) {
    runCatching { sync() } // what wasn't sent yet, if there is a connection
    CocoAuth.account.signOut()
    CloudSync.shared.forget()
    if (remove) birthdays.clear() else birthdays.detach()
    HubReminders.publish()
  }

  /** Signed in to the wrong account: out again, and what is on the phone stays the other account's. */
  suspend fun cancelSignIn() {
    CocoAuth.account.signOut()
    CloudSync.shared.forget()
  }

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
    CloudSync.init(this, account, APP_ID).check()
    // Signed in to the same account, Calendar has the dates from the servers.
    HubReminders.install(this, DateReminders({ birthdays }) { PhoneApps(this).state(CALENDAR_APP, account) == PhoneAppState.READY })
    SyncWorker.schedule(this)
    scope.launch { birthdays.load() }
    scope.launch { account.state.collect { if (it is AccountState.SignedIn) SyncWorker.request(this@BirthdayApp) } }
  }

  companion object {
    fun of(context: Context): BirthdayApp = context.applicationContext as BirthdayApp
  }
}
