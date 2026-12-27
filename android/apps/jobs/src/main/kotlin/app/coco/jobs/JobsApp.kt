package app.coco.jobs

import android.app.Application
import android.content.Context
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoAuthConfig
import app.coco.core.cloud.CloudSync
import app.coco.core.common.CrashReporter
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import app.coco.core.handover.CalendarReminders
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.push.ItemApp
import app.coco.core.push.NoItemActions
import app.coco.core.push.NoPush
import app.coco.core.push.socket.SocketTransport
import app.coco.core.store.CocoStore
import app.coco.jobs.data.Drafts
import app.coco.jobs.data.DueJob
import app.coco.jobs.data.JobsApi
import app.coco.jobs.data.NewJobDraft
import app.coco.jobs.data.PhoneData
import app.coco.jobs.data.RegisterWorker
import app.coco.jobs.data.Registration
import app.coco.jobs.data.SeenStore
import app.coco.jobs.data.ServerData
import app.coco.jobs.data.Tracker
import app.coco.jobs.data.TrackerDb
import app.coco.jobs.data.TrackerReminders
import app.coco.jobs.data.due
import app.coco.jobs.data.failure
import app.coco.jobs.data.followUpsArePushed
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The app id of Coco Auth sessions and of push payloads. */
const val APP_ID = "jobs"

class JobsApp : Application() {
  /** Background work. A failure in it is recorded (the next launch shows it) instead of taking the app down. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> CrashReporter.record(this, error) })

  /** Small private storage of the app (this phone's id on the server). */
  val kv: KeyValueStore by lazy { SharedPreferencesStore(this, "jobs") }

  val api: JobsApi by lazy { JobsApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account, onDays = { CalendarReminders.requestPublish() }) }

  /** What was last seen of the server, readable offline, and changing it. */
  val data: ServerData by lazy { ServerData(SeenStore(CocoStore.get(this)), scope) { api } }

  /** The jobs of somebody without a server. */
  val tracker: Tracker by lazy { Tracker({ TrackerDb.open(this) }, onChange = { CalendarReminders.requestPublish() }) }
  val phone: PhoneData by lazy { PhoneData(tracker, scope) }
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
    CloudSync.init(this, account, APP_ID).check()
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
    CalendarReminders.install(this, TrackerReminders(::due))
    RegisterWorker.schedule(this)
    scope.launch {
      account.state.collect {
        // It says SignedOut at every start without an account too, and when the server ended the session. What was seen
        // of the server goes; what wasn't sent yet (an answer, a job being added) stays, also when the next sign-in is to
        // another server. Only signing out on purpose drops it (signOut).
        if (it is AccountState.SignedOut) {
          data.clear()
          Registration.clear(this@JobsApp)
          File(cacheDir, DOCUMENTS_DIR).deleteRecursively()
          CocoPush.signedOut(this@JobsApp)
          CalendarReminders.requestPublish()
        }
        if (it is AccountState.SignedIn) {
          // Every start (and every sign-in): the server hears of this phone, and the app what the server can do.
          runCatching { Registration.register(this@JobsApp) }
          moveToServer()
          CalendarReminders.requestPublish()
        }
      }
    }
  }

  /** What Calendar rings for: the jobs on this phone (with a server, those it didn't take) and those on the server. */
  private suspend fun due(): List<DueJob> {
    val here = tracker.everything().mapNotNull { it.due() }
    if (!CocoAuth.account.isSignedIn) return here
    data.refreshDue()
    return here + data.due.value.map { if (followUpsArePushed()) it.copy(followUpAt = null) else it }
  }

  /** What was kept on this phone goes to the server; what it doesn't take stays here, and the Jobs tab says so. */
  suspend fun moveToServer() {
    if (tracker.handOver(api::moveJob)) {
      failure { data.jobs.refresh() }
      failure { data.today.refresh() }
    }
  }

  /** Whether something the owner wrote is only on this phone. */
  suspend fun unsent(): Boolean = withContext(Dispatchers.IO) { newJob.state.value?.text?.isNotBlank() == true || drafts.unsaved() }

  /** Signing out on purpose: nothing of the account stays. */
  suspend fun signOut() {
    Registration.forget(this)
    drafts.clear()
    newJob.clear()
    CocoAuth.account.signOut()
    CloudSync.shared.forget()
  }

  companion object {
    private const val CHANNEL_NOTICES = "notices"

    /** Under the cache: documents and CVs fetched for another app (res/xml/document_paths.xml). */
    const val DOCUMENTS_DIR = "documents"

    fun of(context: Context): JobsApp = context.applicationContext as JobsApp
  }
}
