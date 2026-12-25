package app.coco.push

import android.Manifest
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.SyncScreen
import app.coco.core.cloud.ownServer
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.push.ui.HomeScreen
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey
@Serializable data object Account : NavKey
@Serializable data object SetUp : NavKey

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(PushBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(PushBrand.appName)
          NewVersionDialog(PushBrand.appName)
          Pages(PushApp.of(this))
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    // Android may have refused to start the connection in the background.
    lifecycleScope.launch { if (CocoAuth.account.isSignedIn) CocoPush.start(this@MainActivity) }
  }
}

@Composable
private fun Pages(app: PushApp) {
  val backStack = rememberNavBackStack(Home)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  if (Build.VERSION.SDK_INT >= 33) {
    // For the permanent notification of the connection, and the word that this phone was signed out.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
  }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(app, onSetUp = { backStack.add(SetUp) }, onAccount = { backStack.add(Account) }) }
      entry<Account> {
        CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = { app.signOut() }, ownServer = ownServer(CloudSync.shared))
      }
      entry<SetUp> {
        SyncScreen(
          CocoAuth.account, PushBrand.appName, "", CloudSync.shared, onBack = back, onDone = back,
          title = "Set up Coco Push",
          why = "Your apps' servers send notifications to a server of your own, and it passes them to this phone.",
        )
      }
    },
  )
}
