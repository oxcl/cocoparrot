package app.coco.jobs

import android.content.Context
import app.coco.core.auth.CocoAuth
import app.coco.core.handover.CalendarReminders
import app.coco.core.items.CocoItem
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
    JobsApp.of(context).scope.launch {
      runCatching { Registration.register(context) }
      // With push follow-ups come from the server, without it Calendar rings for them.
      CalendarReminders.publish()
    }
  }

  /** The next request to Coco Auth finds out why: a phone that was removed is signed out too. */
  override fun onDropped(context: Context) {
    JobsApp.of(context).scope.launch { runCatching { CocoAuth.account.refreshUser() } }
  }
}
