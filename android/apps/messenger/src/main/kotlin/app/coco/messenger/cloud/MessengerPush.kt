package app.coco.messenger.cloud

import android.content.Context
import app.coco.core.items.CocoItem
import app.coco.core.push.PushHandler
import app.coco.messenger.CocoApp
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.notify.SMS_APP
import kotlinx.coroutines.launch

/** Push from the messenger server (docs/SHARED.md §5); core:push reads it and hands it here. */
object MessengerPush : PushHandler {
  /** A new SMS on one of the user's other phones: the same path as one that arrives on this phone. */
  override fun onItem(context: Context, item: CocoItem) {
    if (item.app == SMS_APP) MessengerItems.notify(context, item)
  }

  /**
   * Something changed elsewhere: messages queued for this phone's SIMs (sent from the web or another phone), read
   * state, spam or trash changed on another client, the drawer's counts.
   */
  override fun onSync(context: Context, app: String) {
    CloudSync.checkOutbox(context, urgent = true)
    CloudSync.pullChanges(context)
    if (Cloud.registered.value) (context.applicationContext as? CocoApp)?.scope?.launch { runCatching { Cloud.refreshViews(context) } }
  }

  override fun onRegistrationChanged(context: Context) = CloudSync.sendPush(context)

  /** The next request to the server finds out why (signed out: the account says so and the registration goes). */
  override fun onDropped(context: Context) = CloudSync.pullChanges(context)
}
