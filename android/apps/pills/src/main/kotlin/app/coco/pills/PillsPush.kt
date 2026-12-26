package app.coco.pills

import android.content.Context
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.push.PushHandler
import app.coco.pills.data.SyncWorker
import kotlinx.coroutines.launch

/**
 * Push from the pills server (docs/pills/API.md): `kind=sync` says something changed on another device (sync now, so an
 * answered dose stops ringing here); `kind=notice` (the test notification) is shown as it is. Coco Calendar rings
 * the reminders: the server sends no items.
 */
object PillsPush : PushHandler {
  override fun onItem(context: Context, item: CocoItem) = Unit

  override fun onSync(context: Context, app: String) {
    if (CocoAuth.account.isSignedIn) SyncWorker.request(context)
  }

  override fun onRegistrationChanged(context: Context) {
    val app = context.applicationContext as PillsApp
    // Offline: the next sync, as soon as there is a network, registers too.
    app.scope.launch { runCatching { app.registration.sendPush() }.onFailure { SyncWorker.request(app) } }
  }
}
