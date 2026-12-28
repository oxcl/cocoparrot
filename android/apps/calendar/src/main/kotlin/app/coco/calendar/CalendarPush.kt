package app.coco.calendar

import android.content.Context
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.push.PushHandler
import app.coco.calendar.data.SyncWorker
import kotlinx.coroutines.launch

/**
 * Push from the calendar server (docs/calendar/API.md): `kind=sync` says something changed elsewhere (sync now, so
 * the alerts here are right); `kind=notice` (the test notification) is shown as it is. The reminders themselves
 * are on the phone, and Coco Cloud rings them: the server sends no items.
 */
object CalendarPush : PushHandler {
  override fun onItem(context: Context, item: CocoItem) = Unit

  override fun onSync(context: Context, app: String) {
    if (CocoAuth.account.isSignedIn) SyncWorker.request(context)
  }

  override fun onRegistrationChanged(context: Context) {
    val app = context.applicationContext as CalendarApp
    // Offline: the next sync, as soon as there is a network, registers too.
    app.scope.launch { runCatching { app.registration.sendPush() }.onFailure { SyncWorker.request(app) } }
  }
}
