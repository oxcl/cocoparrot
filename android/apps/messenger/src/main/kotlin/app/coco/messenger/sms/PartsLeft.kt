package app.coco.messenger.sms

import android.content.Context
import androidx.core.content.edit

/**
 * A long text goes out as several SMS, and the radio answers for each: it is sent once all of them are, and failed as soon
 * as one is. What is still out is kept on disk, since the answers can come after the app was closed.
 */
class PartsLeft(context: Context, answers: String = SENT) {
  private val prefs = context.getSharedPreferences(answers, Context.MODE_PRIVATE)

  fun start(messageId: Long, parts: Int) = prefs.edit(commit = true) { putString("$messageId", (0 until parts).joinToString(",")) }

  /** The radio's answer for one part: whether the message is now sent (true) or failed (false), or null if that isn't decided or already was. */
  fun answered(messageId: Long, part: Int, ok: Boolean): Boolean? {
    val (left, result) = after(prefs.getString("$messageId", null), part, ok)
    prefs.edit(commit = true) { if (left == null) remove("$messageId") else putString("$messageId", left) }
    return result
  }

  companion object {
    /** Whether it went out, and whether it arrived. */
    const val SENT = "sms_parts"
    const val DELIVERED = "sms_parts_delivered"

    /** What is left of [left] (the numbers of the parts still out) after an answer, and what that decides. */
    internal fun after(left: String?, part: Int, ok: Boolean): Pair<String?, Boolean?> {
      if (left == null) return null to null
      if (!ok) return null to false
      val rest = left.split(',') - "$part"
      return if (rest.isEmpty()) null to true else rest.joinToString(",") to null
    }
  }
}
