package app.coco.pills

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
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.common.CrashReporter
import app.coco.core.push.CocoPush
import app.coco.core.handover.CalendarReminders
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.core.ui.NotificationSetupScreen
import app.coco.pills.ui.LocalRepository
import app.coco.pills.ui.NOTIFICATIONS_ABOUT
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(PillsBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          // A crash from last time is shown on its own first: if the app itself crashes while opening, this still comes up.
          var crash by remember { mutableStateOf(CrashReporter.takeUnseen(this@MainActivity)) }
          if (crash == null) NewVersionDialog(PillsBrand.appName)
          val state by CocoAuth.account.state.collectAsStateWithLifecycle()
          var notificationsChosen by remember { mutableStateOf(CocoPush.choice.value != null) }
          if (crash != null) {
            CrashDialog(crash!!, PillsBrand.appName, onDismiss = { crash = null })
          } else if (state is AccountState.SignedIn && !notificationsChosen) {
            // Only with an account does anything arrive here: the reminders are Calendar's.
            NotificationSetupScreen(NOTIFICATIONS_ABOUT, onDone = { notificationsChosen = true })
          } else {
            // Coming back to the app: catch up with the server, and tell Calendar what to ring (its answers, the time zone).
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
              val app = application as PillsApp
              CocoPush.start(app) // Android may have refused it while the app was closed
              lifecycleScope.launch {
                CalendarReminders.publish()
                runCatching { app.sync.sync() }
              }
            }
            CompositionLocalProvider(LocalRepository provides (application as PillsApp).repo) { MainNavigation(state) }
          }
        }
      }
    }
  }
}
