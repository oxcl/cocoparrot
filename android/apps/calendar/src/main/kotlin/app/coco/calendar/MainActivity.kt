package app.coco.calendar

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.coco.calendar.ui.LocalRefresh
import app.coco.calendar.ui.LocalRepository
import app.coco.core.alarm.AskAlarmPermissions
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.common.CrashReporter
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CrashDialog
import app.coco.core.update.NewVersionDialog
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private val app get() = application as CalendarApp

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    // Not again when the screen is rotated, or the app is reopened from the recent apps.
    if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
    setContent {
      CocoTheme(CalendarBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          // A crash from last time is shown on its own first: if the app itself crashes while opening, this still comes up.
          var crash by remember { mutableStateOf(CrashReporter.takeUnseen(this@MainActivity)) }
          if (crash == null) NewVersionDialog(CalendarBrand.appName)
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          if (crash != null) {
            CrashDialog(crash!!, CalendarBrand.appName, onDismiss = { crash = null })
          } else if (state is AccountState.SignedIn) {
            AskAlarmPermissions()
            // Coming back to the app: catch up with the server, and look at the alarms again (permissions, time zone).
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
              lifecycleScope.launch {
                CocoAlarms.refresh()
                runCatching { app.sync.sync() }
              }
            }
            CompositionLocalProvider(LocalRepository provides app.repo, LocalRefresh provides app::refresh) { MainNavigation(app.incoming) }
          } else {
            CocoSignInScreen(CocoAuth.account, CalendarBrand.appName, onSignedIn = {})
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    take(intent)
  }

  private fun take(intent: Intent) {
    lifecycleScope.launch { IncomingIntents.read(this@MainActivity, intent)?.let { app.incoming.value = it } }
  }
}
