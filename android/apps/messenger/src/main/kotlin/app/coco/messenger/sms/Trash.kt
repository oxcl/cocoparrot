package app.coco.messenger.sms

import android.content.Context
import app.coco.messenger.data.HiddenSms
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.SmsRepository
import app.coco.messenger.ui.ForSmsApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What was deleted stays in the trash for a while, then it is deleted for good. The server does the same with its copies (workers/messenger/src/core.ts). */
object Trash {
  const val DAYS = 30L

  suspend fun empty(context: Context) = withContext(Dispatchers.IO) {
    if (!ForSmsApp.granted(context)) return@withContext // only then may it delete, and see everything
    val phone = PhoneState.get(context)
    val old = due(phone.hidden().values, System.currentTimeMillis())
    if (old.isEmpty()) return@withContext
    val repo = SmsRepository(context)
    val there = repo.messagesByIds(old.map { it.id }).associateBy { it.id }
    // A later SMS with the same row id isn't the one that was deleted.
    for (h in old) if (there[h.id]?.date == h.date) repo.delete(h.id) else if (h.id in there) phone.forget(h.id)
  }

  internal fun due(hidden: Collection<HiddenSms>, now: Long): List<HiddenSms> =
    hidden.filter { it.trashed && it.trashedAt != null && it.trashedAt < now - TimeUnit.DAYS.toMillis(DAYS) }
}
