package app.coco.jobs

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.push.CocoNotifier
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.NotificationSetupScreen
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.jobs.ui.LocalData
import app.coco.jobs.ui.LocalDrafts
import app.coco.jobs.ui.LocalNewJob
import app.coco.jobs.ui.NOTIFICATIONS_ABOUT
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
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          // Kept until the setup screen is done with its questions, which come after the choice.
          var chosen by rememberSaveable { mutableStateOf(CocoPush.choice.value != null) }
          when {
            state !is AccountState.SignedIn -> CocoSignInScreen(CocoAuth.account, JobsBrand.appName, onSignedIn = {})
            !chosen -> NotificationSetupScreen(NOTIFICATIONS_ABOUT, onDone = { chosen = true })
            else -> {
              val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
              LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33 && !CocoNotifier.canPost(this@MainActivity)) permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
              CompositionLocalProvider(
                LocalData provides app.data,
                LocalDrafts provides app.drafts,
                LocalNewJob provides app.newJob,
              ) {
                MainNavigation(toToday = showToday)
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
