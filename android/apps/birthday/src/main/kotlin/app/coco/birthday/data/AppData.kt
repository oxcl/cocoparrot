package app.coco.birthday.data

import app.coco.core.cloud.CloudSync
import kotlinx.coroutines.CoroutineScope

/**
 * What the screens work with. [scope] is the app's: what runs there goes on when a screen is left. [sync] does nothing
 * without an account, and throws when the server can't be reached.
 */
class AppData(
  val birthdays: Birthdays,
  val scope: CoroutineScope,
  val server: () -> String,
  val cloud: CloudSync?,
  val sync: suspend () -> Unit,
  val signOut: suspend (remove: Boolean) -> Unit,
) {
  /** Why something failed, in words for the screen. */
  fun reason(e: Throwable): String = e.reason(server())
}
