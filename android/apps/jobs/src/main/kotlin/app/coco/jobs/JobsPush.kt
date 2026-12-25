package app.coco.jobs

import android.content.Context
import android.content.Intent
import app.coco.core.auth.CocoAuth
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions
import app.coco.core.push.PushHandler
import app.coco.jobs.data.Registration
import kotlinx.coroutines.launch

/**
 * Push from the jobs server (docs/jobs/API.md): one `kind=notice` per event, which core:push shows as it is (channel and
 * look: [JobsApp] installs them). The server sends no items, so there is nothing else to do.
 */
object JobsPush : PushHandler {
  override fun onItem(context: Context, item: CocoItem) = Unit

  override fun onRegistrationChanged(context: Context) {
    if (!CocoAuth.account.isSignedIn) return
    JobsApp.of(context).scope.launch { runCatching { Registration.register(context) } }
  }

  /** The next request to Coco Auth finds out why: a phone that was removed is signed out too. */
  override fun onDropped(context: Context) {
    JobsApp.of(context).scope.launch { runCatching { CocoAuth.account.refreshUser() } }
  }
}

/** core:push's notifications want item actions; job notifications are notices without any, so these do nothing. */
object NoItemActions : ItemActions {
  override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) = Unit

  override fun openIntent(context: Context, item: CocoItem): Intent =
    context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
}
