package app.coco.calendar

import android.content.Context
import android.content.Intent
import android.os.Looper
import app.coco.core.alarm.CocoAlarms
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.push.PushHandler
import app.coco.calendar.data.SyncWorker
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Push from the calendar server (docs/calendar/API.md): `kind=sync` says something changed elsewhere (sync now, so
 * the alerts here are right); `kind=notice` (the test notification) is shown as it is. The reminders themselves
 * are on the phone: the server sends no items.
 */
object CalendarPush : PushHandler {
  override fun onItem(context: Context, item: CocoItem) = Unit

  /** Also sent when an alarm is due, for a phone that slept through it: so the alarms come first, before Android lets the app sleep again. */
  override fun onSync(context: Context, app: String) {
    if (Looper.getMainLooper().isCurrentThread) CocoAlarms.requestRefresh() else runBlocking { withTimeoutOrNull(HOLD_MS) { CocoAlarms.refresh() } }
    if (CocoAuth.account.isSignedIn) SyncWorker.request(context)
  }

  /** Google gives an app about 10 seconds for a message. */
  private const val HOLD_MS = 8_000L

  override fun onRegistrationChanged(context: Context) {
    val app = context.applicationContext as CalendarApp
    app.scope.launch { runCatching { app.registration.register() } }
  }
}

/** core:push's notifications want item actions; calendar notices have none, so these do nothing. */
object NoItemActions : ItemActions {
  override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) = Unit

  override fun openIntent(context: Context, item: CocoItem): Intent =
    context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
}
