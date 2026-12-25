package app.coco.pills

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.pills.ui.HomeScreen
import app.coco.pills.ui.PillDetailScreen
import app.coco.pills.ui.PillWizardScreen
import app.coco.pills.ui.app
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey

/** A new pill, or with [pillId] an existing one being changed. */
@Serializable data class PillEdit(val pillId: String? = null) : NavKey

@Serializable data class PillDetail(val pillId: String) : NavKey

/** The Coco account, from Settings. */
@Serializable data object Account : NavKey

@Composable
fun MainNavigation() {
  val app = app(LocalContext.current)
  val backStack = rememberNavBackStack(Home)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(onOpenPill = { backStack.add(PillDetail(it)) }, onAdd = { backStack.add(PillEdit()) }, onAccount = { backStack.add(Account) }) }
      entry<Account> {
        CocoAccountScreen(CocoAuth.account, onBack = back, onSignOut = {
          // In the app's scope: leaving the screen must not stop a sign-out halfway.
          app.scope.launch { app.registration.signOut { CocoAuth.account.signOut() } }.join()
        })
      }
      entry<PillEdit> { key -> PillWizardScreen(key.pillId, onBack = back) }
      entry<PillDetail> { key -> PillDetailScreen(key.pillId, onBack = back, onEdit = { backStack.add(PillEdit(key.pillId)) }) }
    },
  )
}
