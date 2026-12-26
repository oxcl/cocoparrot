package app.coco.jobs

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.jobs.ui.JobsOnboarding
import app.coco.jobs.ui.LocalData
import app.coco.jobs.ui.LocalDrafts
import app.coco.jobs.ui.LocalNewJob
import app.coco.jobs.ui.WithoutServer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

class MainActivity : ComponentActivity() {
  /** A notification was tapped while the app was open (a fresh start shows Today anyway). */
  private val toToday = Channel<Unit>(Channel.CONFLATED)
  private val showToday = toToday.receiveAsFlow()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = JobsApp.of(this)
    if (savedInstanceState == null) takeShared(intent)
    setContent {
      CocoTheme(JobsBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(JobsBrand.appName)
          NewVersionDialog(JobsBrand.appName)
          CompositionLocalProvider(LocalData provides app.data, LocalDrafts provides app.drafts, LocalNewJob provides app.newJob) {
            OnboardingGate(JobsOnboarding) {
              val state by CocoAuth.account.state.collectAsStateWithLifecycle()
              when (val now = state) {
                is AccountState.SignedIn -> MainNavigation(toToday = showToday)
                is AccountState.SignedOut -> WithoutServer(now.ended)
              }
            }
          }
        }
      }
    }
  }

  /** Every time the app comes to the front: the connection is there, also if Android had refused or stopped it. */
  override fun onStart() {
    super.onStart()
    CocoPush.start(this)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (intent.action == ACTION_TODAY) toToday.trySend(Unit)
    takeShared(intent)
  }

  /** Text shared from another app is a job to add. It waits in the draft until the owner has signed in and confirmed it. */
  private fun takeShared(intent: Intent) {
    // Reopened from the recent apps, Android hands over the same intent again.
    if (intent.action != Intent.ACTION_SEND || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
    // Browsers and mail apps may send styled text, which isn't a String.
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    if (!text.isNullOrBlank()) JobsApp.of(this).newJob.start(text.trim())
  }

  companion object {
    private const val ACTION_TODAY = "app.coco.jobs.TODAY"

    /** Opens the app on Today, wherever it was: what a tap on a notification does. */
    fun today(context: Context): Intent = Intent(context, MainActivity::class.java).setAction(ACTION_TODAY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
