package app.coco.birthday.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.birthday.BirthdayApp
import app.coco.birthday.data.SyncWorker
import app.coco.core.auth.CocoAuth
import app.coco.core.auth.OtherAccountsData
import kotlinx.coroutines.launch

/** Signed in while another account's people are still on this phone: nothing is sent until it is said what happens to them. */
@Composable
fun OtherAccountsPeople(app: BirthdayApp) {
  val state by CocoAuth.account.state.collectAsStateWithLifecycle()
  var whose by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(state) { whose = app.accountKey()?.let { app.birthdays.belongsToAnother(it) } }
  val owner = whose ?: return
  val unsent by produceState(false, owner) { value = app.birthdays.unsent() }
  OtherAccountsData("birthdays", owner, CocoAuth.account.user?.username.orEmpty(), unsent, onCancel = { app.scope.launch { app.cancelSignIn() } }) { keep ->
    whose = null
    app.scope.launch {
      if (keep) app.birthdays.detach() else app.birthdays.clear()
      SyncWorker.request(app)
    }
  }
}
