package app.coco.cloud

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import app.coco.core.cloud.CocoCloud
import app.coco.core.onboarding.OnboardingGate
import app.coco.core.push.CocoPush
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.UnseenCrashDialog
import app.coco.core.ui.close
import app.coco.core.ui.closeAll
import app.coco.core.update.NewVersionDialog
import app.coco.cloud.ui.AiScreen
import app.coco.cloud.ui.AskPage
import app.coco.cloud.ui.CloudSteps
import app.coco.cloud.ui.HomeScreen
import app.coco.cloud.ui.openApp
import app.coco.cloud.ui.CloudOnboarding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey
@Serializable data object Account : NavKey
@Serializable data object SignIn : NavKey
/** [backToApp]: another app opened it, and is where the person goes back to. */
@Serializable data class Ai(val backToApp: Boolean = false) : NavKey

class MainActivity : ComponentActivity() {
  /** The page another app wants opened (CocoCloud.open), until it is. */
  private val wanted = MutableStateFlow<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (savedInstanceState == null) wanted.value = intent.getStringExtra(CocoCloud.PAGE)
    setContent {
      CocoTheme(CloudBrand) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          UnseenCrashDialog(CloudBrand.appName)
          NewVersionDialog(CloudBrand.appName)
          OnboardingGate(CloudOnboarding) { Pages(CloudApp.of(this), wanted) }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    wanted.value = intent.getStringExtra(CocoCloud.PAGE)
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
private fun Pages(app: CloudApp, wanted: MutableStateFlow<String?>) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  LaunchedEffect(Unit) { app.cloudflare.goesOn.collect { openApp(context, it) } }
  val asking = app.cloudflare.state.collectAsStateWithLifecycle().value.asking
  if (asking != null) return CloudSteps(app.cloudflare, CloudSync.shared) { AskPage(app, asking) }
  val backStack = rememberNavBackStack(Home)
  LaunchedEffect(Unit) {
    wanted.filterNotNull().collect {
      wanted.value = null
      // Without a server there is nothing to set it on yet: the first page has the sign-in.
      backStack.closeAll()
      if (it == CocoCloud.AI && CloudSync.shared.state.value.access != null) backStack.add(Ai(backToApp = true))
    }
  }
  NavDisplay(
    backStack = backStack,
    onBack = { backStack.close(backStack.last()) },
    entryProvider = entryProvider {
      entry<Home> { CloudSteps(app.cloudflare, CloudSync.shared) { HomeScreen(app, onSignIn = { backStack.add(SignIn) }, onAccount = { backStack.add(Account) }, onAi = { backStack.add(Ai()) }) } }
      entry<Account> { CocoAccountScreen(CocoAuth.account, onBack = { backStack.close(Account) }, onSignOut = { app.signOut() }) }
      entry<Ai> { page ->
        val leave: () -> Unit = {
          CloudSync.shared.dismiss()
          backStack.close(page)
          if (page.backToApp) activity?.moveTaskToBack(true)
        }
        BackHandler(onBack = leave)
        AiScreen(CloudSync.shared, onBack = leave)
      }
      entry<SignIn> { CocoSignInScreen(CocoAuth.account, CloudBrand.appName, onSignedIn = { backStack.close(SignIn) }, onBack = { backStack.close(SignIn) }) }
    },
  )
}
