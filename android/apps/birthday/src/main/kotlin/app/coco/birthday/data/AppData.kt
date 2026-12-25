package app.coco.birthday.data

import app.coco.core.auth.PhoneAppState
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope

/**
 * What the screens work with. [scope] is the app's: what runs there goes on when a screen is left. [server] is the address
 * shown when it can't be reached. [calendar] looks whether Coco Calendar on this phone can remind of the dates.
 */
class AppData(val birthdays: Birthdays, val api: BirthdayApi, val scope: CoroutineScope, val server: () -> String, val calendar: suspend () -> PhoneAppState) {
  /** Why something failed, in words for the screen. */
  fun reason(e: Throwable): String = e.reason(server())

  /** The server counts the days in this phone's time zone. */
  suspend fun keepTimeZone() {
    val here = TimeZone.getDefault().id
    val settings = api.settings()
    if (settings.timeZone != here) api.saveSettings(settings.copy(timeZone = here))
  }
}
