package app.coco.pills

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.AccountState
import app.coco.core.auth.OtherAccountsData
import app.coco.core.onboarding.AccountPage
import app.coco.core.ui.close
import app.coco.pills.data.isOfAnotherThan
import app.coco.pills.ui.HomeScreen
import app.coco.pills.ui.PillDetailScreen
import app.coco.pills.ui.PillWizardScreen
import app.coco.pills.ui.PillsOnboarding
import app.coco.pills.ui.app
import app.coco.pills.ui.rememberSnapshot
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey

/** A new pill, or with [pillId] an existing one being changed. */
@Serializable data class PillEdit(val pillId: String? = null) : NavKey

@Serializable data class PillDetail(val pillId: String) : NavKey

/** The account and sync, from Settings. */
@Serializable data object Account : NavKey

@Composable
fun MainNavigation(account: AccountState) {
  val app = app(LocalContext.current)
  val backStack = rememberNavBackStack(Home)
  NavDisplay(
    backStack = backStack,
    onBack = { backStack.close(backStack.last()) },
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(account, onOpenPill = { backStack.add(PillDetail(it)) }, onAdd = { backStack.add(PillEdit()) }, onAccount = { backStack.add(Account) }) }
      entry<Account> {
        AccountPage(
          PillsOnboarding, onBack = { backStack.close(Account) }, what = "pills", unsent = app::unsent,
          // In the app's scope: leaving the screen must not stop a sign-out halfway.
          onSignOut = { remove -> app.scope.launch { app.signOut(keep = !remove) }.join() },
        )
      }
      entry<PillEdit> { key -> PillWizardScreen(key.pillId, onBack = { backStack.close(key) }) }
      entry<PillDetail> { key -> PillDetailScreen(key.pillId, onBack = { backStack.close(key) }, onEdit = { backStack.add(PillEdit(key.pillId)) }) }
    },
  )

  val user = (account as? AccountState.SignedIn)?.user
  val snap = rememberSnapshot()
  if (user != null && snap.isOfAnotherThan(app.keyOf(user))) {
    val unsent by produceState(false, user) { value = app.unsent() }
    OtherAccountsData(
      "pills", snap.ownerName ?: snap.owner!!, user.username, unsent,
      onCancel = { app.scope.launch { app.signOut(keep = null) } },
    ) { keep -> app.scope.launch { app.takeOver(keep) } }
  }
}
