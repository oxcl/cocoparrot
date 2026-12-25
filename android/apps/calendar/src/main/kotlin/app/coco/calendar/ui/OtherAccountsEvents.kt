package app.coco.calendar.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.calendar.CalendarApp
import app.coco.core.auth.AccountState
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.OtherAccountsData
import kotlinx.coroutines.launch

/** Signed in, but the events here are another account's: nothing is synced before the person says what happens to them. */
@Composable
fun OtherAccountsEvents(app: CalendarApp) {
  val account by CocoAuth.account.state.collectAsStateWithLifecycle()
  val owner by app.repo.owner.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val user = (account as? AccountState.SignedIn)?.user ?: return
  if (!app.isAnothers(owner)) return
  val unsent by produceState(false, owner) { value = app.repo.hasUnsent() }
  OtherAccountsData("events", owner!!.name, user.username, unsent, onCancel = { scope.launch { app.cancelSignIn() } }) { keep -> scope.launch { app.takeOver(keep) } }
}
