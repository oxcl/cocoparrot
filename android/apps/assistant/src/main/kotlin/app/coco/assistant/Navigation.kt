package app.coco.assistant

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.assistant.ui.HomeScreen
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey

/** The Coco account, from [Home]. */
@Serializable data object Account : NavKey

@Composable
fun MainNavigation() {
  val backStack = rememberNavBackStack(Home)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(onAccount = { backStack.add(Account) }) }
      entry<Account> { CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = { CocoAuth.account.signOut() }) }
    },
  )
}
