package app.coco.dialer

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.CloudSync
import app.coco.core.common.CrashReporter
import app.coco.dialer.call.CallNotifications
import app.coco.dialer.data.AndroidPhone
import app.coco.dialer.data.ContactSync
import app.coco.dialer.data.DialerApi
import app.coco.dialer.data.DialerData
import app.coco.dialer.data.SyncFile
import app.coco.dialer.data.SyncWorker
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The app id of Coco Auth sessions. */
const val APP_ID = "dialer"

class DialerApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  val data: DialerData by lazy {
    val auth = CocoAuth.account
    val phone = AndroidPhone(this)
    DialerData(
      phone, scope,
      ContactSync(phone, DialerApi({ auth.servers.serverUrl }, auth), SyncFile(File(filesDir, "sync.json"))),
      account = { (auth.state.value as? AccountState.SignedIn)?.let { "${it.user.id}@${auth.servers.serverUrl}" } },
      signedIn = auth.state.map { it is AccountState.SignedIn }.stateIn(scope, SharingStarted.Eagerly, auth.isSignedIn),
      ended = auth.state.map { (it as? AccountState.SignedOut)?.ended?.reason }.stateIn(scope, SharingStarted.Eagerly, (auth.state.value as? AccountState.SignedOut)?.ended?.reason),
      serverUrl = { auth.servers.serverUrl },
    )
  }

  private val contactsChanged = signal()
  private val callsChanged = signal()
  private var watching = false

  private fun signal() = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, DialerBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  @OptIn(FlowPreview::class)
  override fun onCreate() {
    super.onCreate()
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = DialerBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    CloudSync.init(this, account, APP_ID).check()
    CallNotifications.createChannels(this)
    scope.launch { contactsChanged.debounce(400).collect { data.readPeople() } }
    scope.launch { contactsChanged.debounce(3_000).collect { data.syncContacts() } }
    scope.launch { callsChanged.debounce(200).collect { data.readCalls() } }
    scope.launch {
      account.state.collect {
        if (it is AccountState.SignedIn) {
          SyncWorker.schedule(this@DialerApp)
          data.syncContacts()
        } else {
          SyncWorker.stop(this@DialerApp)
          data.clearStatus()
        }
      }
    }
    start()
  }

  /** Reads the contacts and calls, and again whenever they change. Called again once the permission for it is there. */
  fun start() {
    val phone = data.phone
    if (!watching && phone.canReadContacts && phone.canReadCalls) {
      watching = true
      watch(ContactsContract.AUTHORITY_URI) { contactsChanged.tryEmit(Unit) }
      watch(CallLog.Calls.CONTENT_URI) { callsChanged.tryEmit(Unit) }
    }
    scope.launch { data.refresh() }
  }

  private fun watch(uri: android.net.Uri, changed: () -> Unit) = contentResolver.registerContentObserver(
    uri, true,
    object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) = changed()
    },
  )

  companion object {
    fun of(context: Context): DialerApp = context.applicationContext as DialerApp
  }
}
