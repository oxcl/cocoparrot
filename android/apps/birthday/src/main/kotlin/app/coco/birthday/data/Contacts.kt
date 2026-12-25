package app.coco.birthday.data

import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Event

/** A date stored in a phone contact: month and day, and the year when the contact has one. */
data class ContactDate(val month: Int, val day: Int, val year: Int?) {
  /** The form contacts store it in: `1990-07-14`, or `--07-14` without a year. */
  fun format(): String = if (year != null) "%04d-%02d-%02d".format(year, month, day) else "--%02d-%02d".format(month, day)
}

/** What the app reads from one phone contact. */
data class ContactInfo(val key: String, val name: String, val birthday: ContactDate?, val anniversary: ContactDate?)

/** Reads and writes the phone's contacts (needs READ_CONTACTS, and WRITE_CONTACTS for [addBirthday]). */
object Contacts {
  /** Parses what a contact stores: `1990-07-14`, `--07-14`, `07-14`, optionally followed by a time. A year before 1000 or 1604 (Google's "no year") counts as no year. */
  fun parseDate(raw: String?): ContactDate? {
    val m = raw?.trim()?.let { Regex("""^(?:(\d{4})-|--)?(\d{1,2})-(\d{1,2})(?:$|[T\s].*)""").find(it) } ?: return null
    val month = m.groupValues[2].toInt()
    val day = m.groupValues[3].toInt()
    if (month !in 1..12 || day !in 1..31) return null
    val year = m.groupValues[1].toIntOrNull()?.takeIf { it >= 1000 && it != 1604 }
    return ContactDate(month, day, year)
  }

  /** Contacts whose name matches [query] (best matches first, at most [limit]), each with their birthday and anniversary when they have them. */
  fun search(context: Context, query: String, limit: Int = 5): List<ContactInfo> {
    if (query.isBlank()) return emptyList()
    val found = LinkedHashMap<String, String>()
    context.contentResolver.query(
      Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(query.trim())),
      arrayOf(ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
      null,
      null,
      "${ContactsContract.Contacts.STARRED} DESC, ${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE",
    )?.use { c -> while (c.moveToNext() && found.size < limit) c.getString(0)?.let { found.putIfAbsent(it, c.getString(1).orEmpty()) } }
    return found.map { (key, name) -> events(context, key).firstOrNull() ?: ContactInfo(key, name, null, null) }
  }

  /** Every contact that has a birthday or an anniversary. */
  fun withDates(context: Context): List<ContactInfo> = events(context, null)

  /** Birthday and anniversary of [lookupKey] (or of everyone). */
  private fun events(context: Context, lookupKey: String?): List<ContactInfo> {
    data class Row(var name: String, var birthday: ContactDate? = null, var anniversary: ContactDate? = null)
    val rows = LinkedHashMap<String, Row>()
    val selection = "${ContactsContract.Data.MIMETYPE} = ?" + if (lookupKey != null) " AND ${ContactsContract.Data.LOOKUP_KEY} = ?" else ""
    val args = if (lookupKey != null) arrayOf(Event.CONTENT_ITEM_TYPE, lookupKey) else arrayOf(Event.CONTENT_ITEM_TYPE)
    context.contentResolver.query(
      ContactsContract.Data.CONTENT_URI,
      arrayOf(ContactsContract.Data.LOOKUP_KEY, ContactsContract.Data.DISPLAY_NAME_PRIMARY, Event.START_DATE, Event.TYPE),
      selection,
      args,
      null,
    )?.use { c ->
      while (c.moveToNext()) {
        val key = c.getString(0) ?: continue
        val date = parseDate(c.getString(2)) ?: continue
        val row = rows.getOrPut(key) { Row(c.getString(1).orEmpty()) }
        when (c.getInt(3)) {
          Event.TYPE_BIRTHDAY -> row.birthday = row.birthday ?: date
          Event.TYPE_ANNIVERSARY -> row.anniversary = row.anniversary ?: date
        }
      }
    }
    if (lookupKey != null && rows.isEmpty()) {
      // A contact without any date: still known by name.
      context.contentResolver.query(
        ContactsContract.Contacts.CONTENT_URI,
        arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
        "${ContactsContract.Contacts.LOOKUP_KEY} = ?",
        arrayOf(lookupKey),
        null,
      )?.use { c -> if (c.moveToFirst()) rows[lookupKey] = Row(c.getString(0).orEmpty()) }
    }
    return rows.filterValues { it.birthday != null || it.anniversary != null || lookupKey != null }
      .map { (key, r) -> ContactInfo(key, r.name, r.birthday, r.anniversary) }
  }

  /** The person a contact makes, to prefill the form or to import. */
  fun toPerson(c: ContactInfo): PersonDto = PersonDto(
    name = c.name,
    contactKey = c.key,
    events = listOfNotNull(
      c.birthday?.let { EventDto(BIRTHDAY, month = it.month, day = it.day, year = it.year) },
      c.anniversary?.let { EventDto(ANNIVERSARY, month = it.month, day = it.day, year = it.year) },
    ),
  )

  /**
   * Writes a birthday into the contact, unless it already has one (an existing birthday is never changed).
   * Returns false when the contact has one, or can't be found.
   */
  fun addBirthday(context: Context, lookupKey: String, date: ContactDate): Boolean {
    if (events(context, lookupKey).firstOrNull()?.birthday != null) return false
    val resolver = context.contentResolver
    val contactId = resolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID), "${ContactsContract.Contacts.LOOKUP_KEY} = ?", arrayOf(lookupKey), null)
      ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return false
    val rawId = resolver.query(ContactsContract.RawContacts.CONTENT_URI, arrayOf(ContactsContract.RawContacts._ID), "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0", arrayOf(contactId.toString()), null)
      ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return false
    val values = ContentValues().apply {
      put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
      put(ContactsContract.Data.MIMETYPE, Event.CONTENT_ITEM_TYPE)
      put(Event.TYPE, Event.TYPE_BIRTHDAY)
      put(Event.START_DATE, date.format())
    }
    resolver.applyBatch(ContactsContract.AUTHORITY, arrayListOf(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValues(values).build()))
    return true
  }
}
