package app.coco.coco

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.CocoSignInScreen
import app.coco.core.cloud.CloudSync
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.update.NewVersionDialog
import app.coco.coco.ui.AskPage
import app.coco.coco.ui.CloudSteps
import app.coco.coco.ui.HomeScreen
import app.coco.coco.ui.openApp
import app.coco.coco.ui.HubOnboarding
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey
@Serializable data object Account : NavKey
@Serializable data object SignIn : NavKey

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      CocoTheme(HubBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(HubBrand.appName)
          NewVersionDialog(HubBrand.appName)
          OnboardingGate(HubOnboarding) { Pages(HubApp.of(this)) }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    // Android may have refused to start the connection in the background.
    lifecycleScope.launch {
      CocoAlarms.refresh()
      if (CocoAuth.account.isSignedIn) CocoPush.start(this@MainActivity)
    }
  }
}

@Composable
private fun Pages(app: HubApp) {
  val context = LocalContext.current
  LaunchedEffect(Unit) { app.cloudflare.goesOn.collect { openApp(context, it) } }
  val asking = app.cloudflare.state.collectAsStateWithLifecycle().value.asking
  if (asking != null) return CloudSteps(app.cloudflare, CloudSync.shared) { AskPage(app, asking) }
  val backStack = rememberNavBackStack(Home)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> { CloudSteps(app.cloudflare, CloudSync.shared) { HomeScreen(app, onSignIn = { backStack.add(SignIn) }, onAccount = { backStack.add(Account) }) } }
      entry<Account> { CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = { app.signOut() }) }
      entry<SignIn> { CocoSignInScreen(CocoAuth.account, HubBrand.appName, onSignedIn = { back() }, onBack = back) }
    },
  )
}
