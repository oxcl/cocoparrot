package app.coco.core.push

import android.content.Context
import android.content.Intent
import app.coco.core.items.CocoItem
import app.coco.core.items.ItemAction
import app.coco.core.items.ItemActions

/** For an app whose notifications are only notices: a tap opens the app, and there is nothing else to do. */
object NoItemActions : ItemActions {
  override suspend fun perform(context: Context, item: CocoItem, action: ItemAction, text: String?) = Unit

  override fun openIntent(context: Context, item: CocoItem): Intent =
    context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
}
