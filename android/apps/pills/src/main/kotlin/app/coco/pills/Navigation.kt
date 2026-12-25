package app.coco.pills

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAccountScreen
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.SyncScreen
import app.coco.core.cloud.ownServer
import app.coco.pills.data.isOfAnotherThan
import app.coco.pills.ui.HomeScreen
import app.coco.pills.ui.OtherAccountDialog
import app.coco.pills.ui.PillDetailScreen
import app.coco.pills.ui.PillWizardScreen
import app.coco.pills.ui.SignOutDialog
import app.coco.pills.ui.app
import app.coco.pills.ui.rememberSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey

/** A new pill, or with [pillId] an existing one being changed. */
@Serializable data class PillEdit(val pillId: String? = null) : NavKey

@Serializable data class PillDetail(val pillId: String) : NavKey

/** The Coco account, from Settings. */
@Serializable data object Account : NavKey

/** Turning on sync, for having the pills on other devices too. */
@Serializable data object Sync : NavKey

@Composable
fun MainNavigation(account: AccountState) {
  val app = app(LocalContext.current)
  val backStack = rememberNavBackStack(Home)
  val back: () -> Unit = { backStack.removeLastOrNull() }
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Home> { HomeScreen(account, onOpenPill = { backStack.add(PillDetail(it)) }, onAdd = { backStack.add(PillEdit()) }, onAccount = { backStack.add(if (account is AccountState.SignedIn) Account else Sync) }) }
      entry<Account> {
        // The page waits for the answer; null: not signing out after all.
        var asking by remember { mutableStateOf<CompletableDeferred<Boolean?>?>(null) }
        DisposableEffect(Unit) { onDispose { asking?.complete(null) } }
        CocoAccountScreen(CocoAuth.account, onBack = back, ownServer = ownServer(CloudSync.shared), onSignOut = {
          val answer = CompletableDeferred<Boolean?>()
          asking = answer
          val keep = answer.await()
          asking = null
          // In the app's scope: leaving the screen must not stop a sign-out halfway.
          if (keep != null) app.scope.launch { app.signOut(keep) }.join()
        })
        asking?.let { answer ->
          SignOutDialog(remember { !app.repo.dirty(1).isEmpty }, onDismiss = { answer.complete(null) }, onChoose = { answer.complete(it) })
        }
      }
      entry<Sync> { SyncScreen(CocoAuth.account, PillsBrand.appName, "your pills", CloudSync.shared, onBack = back, onDone = back) }
      entry<PillEdit> { key -> PillWizardScreen(key.pillId, onBack = back) }
      entry<PillDetail> { key -> PillDetailScreen(key.pillId, onBack = back, onEdit = { backStack.add(PillEdit(key.pillId)) }) }
    },
  )

  val user = (account as? AccountState.SignedIn)?.user
  if (user != null && rememberSnapshot().isOfAnotherThan(app.keyOf(user))) {
    OtherAccountDialog(
      user.username, remember { !app.repo.dirty(1).isEmpty },
      onDismiss = { app.scope.launch { app.signOut(keep = null) } },
      onChoose = { keep -> app.scope.launch { app.takeOver(keep) } },
    )
  }
}
