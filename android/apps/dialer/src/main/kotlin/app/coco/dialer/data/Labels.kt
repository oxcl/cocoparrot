package app.coco.dialer.data

import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone

/** The phone's kinds of numbers and addresses as words, the same on every phone and on the web, whatever language the phone speaks. */
enum class Labels(private val words: Map<Int, String>, private val custom: Int, val choices: List<String>) {
  Phones(
    mapOf(
      Phone.TYPE_MOBILE to "Mobile", Phone.TYPE_HOME to "Home", Phone.TYPE_WORK to "Work", Phone.TYPE_MAIN to "Main", Phone.TYPE_OTHER to "Other",
      Phone.TYPE_WORK_MOBILE to "Work mobile", Phone.TYPE_FAX_WORK to "Work fax", Phone.TYPE_FAX_HOME to "Home fax", Phone.TYPE_OTHER_FAX to "Fax",
      Phone.TYPE_PAGER to "Pager", Phone.TYPE_WORK_PAGER to "Work pager", Phone.TYPE_CAR to "Car", Phone.TYPE_COMPANY_MAIN to "Company",
      Phone.TYPE_ASSISTANT to "Assistant", Phone.TYPE_CALLBACK to "Callback",
    ),
    Phone.TYPE_CUSTOM, listOf("Mobile", "Home", "Work", "Main", "Other"),
  ),
  Emails(
    mapOf(Email.TYPE_HOME to "Home", Email.TYPE_WORK to "Work", Email.TYPE_OTHER to "Other", Email.TYPE_MOBILE to "Mobile"),
    Email.TYPE_CUSTOM, listOf("Home", "Work", "Other"),
  );

  fun word(type: Int?, label: String?): String = if (type == null || type == custom) label.orEmpty() else words[type].orEmpty()

  /** The type, and the label for one of the person's own. */
  fun type(word: String): Pair<Int, String?> {
    val known = words.entries.firstOrNull { it.value.equals(word, ignoreCase = true) }
    return when {
      known != null -> known.key to null
      word.isEmpty() -> words.entries.first { it.value == "Other" }.key to null
      else -> custom to word
    }
  }
}
