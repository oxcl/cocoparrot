package app.coco.jobs

import android.app.Application
import android.content.Context
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.common.CrashReporter
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoItemActions
import app.coco.core.push.NoPush
import app.coco.core.push.socket.SocketTransport
import app.coco.core.store.CocoStore
import app.coco.jobs.data.Drafts
import app.coco.jobs.data.JobsApi
import app.coco.jobs.data.NewJobDraft
import app.coco.jobs.data.RegisterWorker
import app.coco.jobs.data.Registration
import app.coco.jobs.data.SeenStore
import app.coco.jobs.data.ServerData
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "jobs"

class JobsApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app (this phone's id on the server). */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "jobs") }

  val api: JobsApi by lazy { JobsApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account) }

  /** What was last seen of the server, readable offline, and changing it. */
  val data: ServerData by lazy { ServerData(SeenStore(CocoStore.get(this)), scope) { api } }
  val newJob: NewJobDraft by lazy { NewJobDraft(kv) }
  val drafts: Drafts by lazy { Drafts(File(noBackupFilesDir, "drafts")) }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(base)
    // First, so even startup crashes are recorded.
    CrashReporter.install(base, JobsBrand.appName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
  }

  override fun onCreate() {
    super.onCreate()
    val safeMode = CrashReporter.crashedRecently(this)
    val account = CocoAuth.init(
      this,
      CocoAuthConfig(
        app = APP_ID,
        appName = JobsBrand.appName,
        defaultAuthUrl = BuildConfig.DEFAULT_AUTH_URL,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        debug = BuildConfig.DEBUG,
      ),
    )
    CocoNotifier.install(
      this,
      ItemApp(
        app = APP_ID,
        name = JobsBrand.appName,
        channel = CHANNEL_NOTICES,
        channelName = getString(R.string.channel_notices),
        fallbackTitle = JobsBrand.appName,
        smallIcon = R.drawable.ic_stat_jobs,
        actions = NoItemActions,
        peek = MainActivity::class.java,
        color = JobsBrand.notificationColor,
        openNotice = MainActivity::today,
      ),
    )
    CocoPush.init(
      this,
      JobsPush,
      own = listOf(
        SocketTransport(
          appName = JobsBrand.appName,
          smallIcon = R.drawable.ic_stat_jobs,
          serverUrl = { account.servers.serverUrl },
          path = "/api/push/socket",
          auth = account,
          signedIn = { account.isSignedIn },
        ),
        NoPush("Nothing is sent. What needs you waits on Today until you open the app.", title = "No notifications", now = "Off"),
      ),
      safeMode = safeMode,
    )
    RegisterWorker.schedule(this)
    scope.launch {
      account.state.collect {
        // Text that isn't saved yet (an answer, a job being added) stays: a session can end on its own. Signing out on
        // purpose drops it too (SettingsScreen).
        if (it is AccountState.SignedOut) {
          data.clear()
          File(cacheDir, DOCUMENTS_DIR).deleteRecursively()
          CocoPush.signedOut(this@JobsApp)
        }
        if (it is AccountState.SignedIn) {
          leaveOtherServer(account.servers.serverUrl)
          // Every start (and every sign-in): the server hears of this phone, and the app what the server can do.
          runCatching { Registration.register(this@JobsApp) }
        }
      }
    }
  }

  /** Signed in to another server than before: nothing of the old one goes there, not even what wasn't saved yet. */
  private fun leaveOtherServer(server: String) {
    val before = kv.getString(KEY_SERVER)
    if (before == server) return
    kv.putString(KEY_SERVER, server)
    if (before == null) return
    drafts.clear()
    newJob.clear()
    data.clear()
    Registration.clear(this)
    File(cacheDir, DOCUMENTS_DIR).deleteRecursively()
  }

  companion object {
    private const val CHANNEL_NOTICES = "notices"

    /** The server last signed in to. */
    private const val KEY_SERVER = "server"

    /** Under the cache: documents and CVs fetched for another app (res/xml/document_paths.xml). */
    const val DOCUMENTS_DIR = "documents"

    fun of(context: Context): JobsApp = context.applicationContext as JobsApp
  }
}
