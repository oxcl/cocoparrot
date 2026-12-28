package app.coco.messenger.cloud

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat
import app.coco.core.items.FilterContact
import app.coco.core.items.ItemText
import app.coco.core.items.TextFold
import app.coco.core.search.SearchPerson
import app.coco.core.store.CocoStore
import app.coco.messenger.notify.SMS_APP
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun canReadContacts(context: Context): Boolean =
  ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

/** The phone's contacts that have a number, by name; none without the permission (which is never asked for here). */
suspend fun phoneContacts(context: Context): List<SearchPerson> = withContext(Dispatchers.IO) {
  if (!canReadContacts(context)) return@withContext emptyList()
  val numbers = LinkedHashMap<String, LinkedHashSet<String>>()
  context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER), null, null, "${Phone.DISPLAY_NAME_PRIMARY} COLLATE NOCASE")
    ?.use { c ->
      while (c.moveToNext()) {
        val name = c.getString(0)?.trim().orEmpty()
        val number = c.getString(1)?.trim().orEmpty()
        if (name.isNotEmpty() && number.isNotEmpty()) numbers.getOrPut(name) { LinkedHashSet() } += number
      }
    }
  numbers.map { (name, n) -> SearchPerson(name, n.toList()) }
}

/** Suggestions for the contact chip: contacts first, then the numbers and names messages came from. */
suspend fun contactSuggestions(context: Context, text: String, limit: Int = 50): List<FilterContact> {
  val contacts = phoneContacts(context).flatMap { p -> p.addresses.map { FilterContact(p.name, it) } }
  val known = contacts.mapNotNull { ItemText.phoneDigits(it.value) }.toSet()
  val senders = (withContext(Dispatchers.IO) { CocoStore.get(context).senders(SMS_APP) } + PhoneSmsIndex.senders(context)).filter { groupOf(it) == null }
  val others = senders.asSequence().filter { ItemText.phoneDigits(it)?.let { d -> d !in known } ?: true }.map { FilterContact(it, it) }
  val wanted = TextFold.normalize(text)
  val digits = text.filter { it.isDigit() }
  return (contacts.asSequence() + others)
    .filter {
      wanted.isEmpty() || TextFold.normalize(it.name).contains(wanted) || TextFold.normalize(it.value).contains(wanted) ||
        (digits.length >= 3 && it.value.filter(Char::isDigit).contains(digits))
    }
    .distinctBy { ItemText.phoneDigits(it.value) ?: TextFold.normalize(it.value) }
    .take(limit)
    .toList()
}
