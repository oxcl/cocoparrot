package app.coco.mail

import android.app.Application
import android.content.Context
import app.coco.core.ai.TranslationPrefs
import app.coco.core.cloud.CloudSync
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.calendar.Calendar
import app.coco.core.common.KeyValueStore
import app.coco.core.ui.Accents
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.settings.SavedSettings
import app.coco.core.store.CocoStore
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mail
import app.coco.core.ui.CocoBrand
import app.coco.core.ui.SidebarController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.io.File

val MailBrand = CocoBrand("Coco Mail", Icons.Outlined.Mail, Accents.Orange)

/** Mail's own small settings (diagnostics, the push token sent), on the shared KeyValueStore so they're testable. */
class MailSettings(val kv: KeyValueStore) {
  constructor(context: Context) : this(SharedPreferencesStore(context, "cocomail"))

  /** Diagnostics: what the last push message did (shown in Settings). */
  var lastPush: String by kv.stringOr("lastPush", "none received yet")

  /** Why the server couldn't be told how to reach this phone, if the last attempt failed (shown in Settings). */
  val pushError = MutableStateFlow<String?>(null)

  private val _calendar = MutableStateFlow(Calendar.of(kv.getString("calendar")))

  /** The calendar every date is shown in first, the other beside it (Gregorian and Shamsi, docs/SHARED.md §7). */
  val calendar: StateFlow<Calendar> = _calendar.asStateFlow()

  fun setCalendar(calendar: Calendar) {
    _calendar.value = calendar
    kv.putString("calendar", calendar.id)
  }
}

/** Process-wide pieces: the one mail API client, settings and the drawer's state, all on the Coco Auth account. */
object Mail {
  lateinit var api: MailApi
    private set
  /** Everything loaded, kept on the phone (core:store): lists, bodies, search hits. */
  lateinit var cache: MailCache
    private set
  /** What is being written, and what waits to be sent. */
  lateinit var drafts: DraftBox
    private set
  lateinit var addresses: AddressBook
  lateinit var senders: Senders
    private set
  lateinit var settings: MailSettings
    private set
  /** How translation behaves (core:ai): the language to translate into and the always / never rules. */
  lateinit var translation: TranslationPrefs
    private set
  /** What the person set, kept on their server too. */
  lateinit var saved: SavedSettings
    private set
  lateinit var notifications: MailNotifications
    private set
  /** The server's drawer (GET /api/views), the selected smart view, kept for offline starts (core:ui). */
  lateinit var sidebar: SidebarController
    private set

  /** Work that outlives any screen. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  fun init(context: Context) {
    val account = CocoAuth.account
    api = MailApi({ account.servers.serverUrl }, account)
    cache = MailCache(CocoStore.get(context), api)
    drafts = DraftBox(File(context.filesDir, "drafts"), { api }, scope)
    addresses = AddressBook(File(context.filesDir, "people.json")) { api }
    senders = Senders(File(context.filesDir, "senders.json")) { api }
    settings = MailSettings(context)
    translation = TranslationPrefs(SharedPreferencesStore(context, "translation"))
    saved = SavedSettings(SharedPreferencesStore(context, "saved-settings"), MailSettingsHere(settings, translation))
    notifications = MailNotifications(context.applicationContext, api.translate, translation)
    sidebar = SidebarController(settings.kv, defaultView = DEFAULT_VIEW.key, fallback = FALLBACK_SIDEBAR) { api.views() }
  }

  /**
   * Signed out anywhere (here, by the server, or no tokens at start): how the phone is reached, the drawer and the cache
   * belong to that session. After CocoPush.init, which it ends.
   */
  fun followAccount(context: Context) {
    val app = context.applicationContext
    // A mail that wasn't sent after all is said where it is seen: in the app when it is open, else in a notification.
    scope.launch { drafts.unsent.collect { if (!AppForeground.on) CocoNotifier.notice(app, MAIL_APP, "unsent-${it.id}", it.message) } }
    // Whatever changes a setting, the server hears of it a moment later.
    scope.launch {
      merge(settings.calendar, translation.settings).collectLatest {
        delay(1_000)
        if (saved.changed().isNotEmpty()) SettingsWorker.start(app)
      }
    }
    scope.launch {
      CocoAuth.account.state.collect {
        if (it is AccountState.SignedIn) {
          drafts.belongsTo(it.user.id.toString())
          OutboxWorker.start(app)
          SettingsWorker.start(app)
        }
        if (it is AccountState.SignedOut) {
          addresses.clear()
          senders.clear()
          saved.forgetWhen()
          MailDelivery.signedOut(app)
          sidebar.clear()
          cache.clear()
        }
      }
    }
  }
}

class MailApp : Application() {
  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // Local capture only: the report is shown on the next start (copy & share); mail has no crash upload endpoint.
    CrashReporter.install(base, MailBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = "mail",
        appName = MailBrand.appName,
        debug = BuildConfig.DEBUG,
      ),
    )
    CloudSync.init(this, account).check()
    Mail.init(this)
    CocoNotifier.install(this, mailItemApp())
    CocoPush.init(this, MailPush, own = MailDelivery.transports(CocoAuth.account), safeMode = CrashReporter.crashedRecently(this))
    Mail.followAccount(this)
    // Every start: make sure the server knows how to reach this phone (sign-in tells it too).
    MailDelivery.register(this)
  }
}
