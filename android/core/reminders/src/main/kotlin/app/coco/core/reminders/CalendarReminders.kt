package app.coco.core.reminders

import android.content.Context
import android.content.Intent
import android.os.Bundle
import app.coco.core.common.CocoApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.TimeZone

/** How a reminder makes itself heard. [wire] is its name in the APIs (docs/SHARED.md §11). */
@Serializable
enum class ReminderStyle(val wire: String) {
  /** One notification. */
  @SerialName("notification") NOTIFICATION("notification"),

  /** A notification that comes again until it is answered. */
  @SerialName("nag") NAG("nag"),

  /** Like a clock alarm, until it is answered. */
  @SerialName("alarm") ALARM("alarm"),
}

/** One time a reminder rings: [before] minutes ahead of its own time. */
@Serializable
data class ReminderAlert(val before: Int = 0, val style: ReminderStyle = ReminderStyle.NAG)

/** Something to be reminded of at [at], "YYYY-MM-DDTHH:mm" on the clock of [timeZone]. [rrule] repeats it (iCalendar). */
@Serializable
data class NewReminder(
  val title: String,
  val at: String,
  val notes: String = "",
  val alerts: List<ReminderAlert> = listOf(ReminderAlert()),
  val rrule: String? = null,
  val timeZone: String = TimeZone.getDefault().id,
)

/** What became of a request. */
sealed interface ReminderResult {
  /** Coco Calendar has it; it rings also without internet, and reaches the other devices when there is some. */
  data class Saved(val id: String) : ReminderResult

  /** Why not, to show to the person. */
  data class Refused(val reason: String) : ReminderResult
}

/**
 * Reminders in the Coco Calendar app on this phone, without internet. An app that takes them down keeps none itself:
 * Calendar stores them, rings and syncs. Needs an app signed with the same key on both sides.
 */
class CalendarReminders(private val context: Context) {
  // Its own scope: a call into another app can't be cancelled, and one that hangs must not hold up the caller.
  private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun add(reminder: NewReminder): ReminderResult = ask(ADD, ReminderWire.json.encodeToString(NewReminder.serializer(), reminder))

  suspend fun setDone(id: String, done: Boolean): ReminderResult = ask(if (done) DONE else NOT_DONE, id)

  suspend fun delete(id: String): ReminderResult = ask(DELETE, id)

  private suspend fun ask(method: String, arg: String): ReminderResult {
    val answer = withTimeoutOrNull(ANSWER_MS) { calls.async { runCatching { call(method, arg) } }.await() }
      ?: return ReminderResult.Refused("Coco Calendar didn't answer. Look there whether it was saved.")
    val bundle = answer.getOrElse { return ReminderResult.Refused("Coco Calendar didn't answer. Look there whether it was saved.") }
      ?: return ReminderResult.Refused("Coco Calendar is not on this phone")
    bundle.getString(ID)?.let { return ReminderResult.Saved(it) }
    return ReminderResult.Refused(bundle.getString(ERROR) ?: "Coco Calendar couldn't save it")
  }

  /** Through an unstable client: if Calendar crashes, this app doesn't go down with it. Null when there is no Calendar. */
  private fun call(method: String, arg: String): Bundle? {
    val authority = context.packageManager.queryIntentContentProviders(Intent(ACTION), 0).map { it.providerInfo }
      .firstOrNull { CocoApps.isOurs(context, it.packageName) }?.authority ?: return null
    return context.contentResolver.acquireUnstableContentProviderClient(authority)?.use { it.call(method, arg, null) ?: Bundle.EMPTY }
  }

  /** The names both sides use; Calendar's `RemindersProvider` answers. */
  companion object {
    const val ACTION = "app.coco.action.REMINDERS"
    const val ADD = "add"
    const val DONE = "done"
    const val NOT_DONE = "notDone"
    const val DELETE = "delete"
    const val ID = "id"
    const val ERROR = "error"
    private const val ANSWER_MS = 10_000L
  }
}

/** How a [NewReminder] is written in a call. */
object ReminderWire {
  val json = Json { encodeDefaults = true }

  /** Null: this is none. */
  fun read(text: String?): NewReminder? = runCatching { json.decodeFromString(NewReminder.serializer(), text!!) }.getOrNull()
}
