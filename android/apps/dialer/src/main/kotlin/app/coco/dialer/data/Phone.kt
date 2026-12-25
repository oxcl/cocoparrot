package app.coco.dialer.data

import android.annotation.SuppressLint
import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentProviderOperation.newDelete
import android.content.ContentProviderOperation.newInsert
import android.content.ContentProviderOperation.newUpdate
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.content.ComponentName
import app.coco.dialer.data.Labels.Emails
import app.coco.dialer.data.Labels.Phones
import android.provider.ContactsContract.CommonDataKinds.Phone as PhoneRow

/** What this app reads from and writes to the phone: its contacts and its call log. */
interface Phone : PhoneBook {
  val canReadContacts: Boolean
  val canReadCalls: Boolean
  fun people(): List<Person>
  fun setStarred(person: Person, starred: Boolean)
  fun calls(): List<LoggedCall>
  fun deleteCalls(ids: List<Long>)
  fun markCallsSeen()
}

/**
 * Accounts whose contacts are the person's own. The others are made by apps for themselves (WhatsApp, Telegram) or are on the SIM:
 * they are shown, and neither written nor sent anywhere.
 */
private val OWN_ACCOUNTS = setOf(null, "com.google", "com.google.android.gm.exchange", "com.android.exchange", "com.xiaomi", "com.android.contacts.default", "vnd.sec.contact.phone", "com.osp.app.signin")

class AndroidPhone(private val context: Context) : Phone {
  private val resolver: ContentResolver = context.contentResolver

  private fun may(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
  override val canReadContacts get() = may(Manifest.permission.READ_CONTACTS) && may(Manifest.permission.WRITE_CONTACTS)
  override val canReadCalls get() = may(Manifest.permission.READ_CALL_LOG)

  private data class Account(val type: String?, val name: String?)
  private class Row(val id: Long, val raw: Long, val mime: String, val value: String, val entry: Entry?)
  private class Found(val lookupKey: String, val starred: Boolean, val displayName: String) {
    val rows = mutableListOf<Row>()
  }

  private fun <T> query(uri: Uri, columns: Array<String>, where: String? = null, args: Array<String>? = null, order: String? = null, read: (Cursor) -> T): List<T> {
    val cursor = checkNotNull(resolver.query(uri, columns, where, args, order)) { "The phone's contacts can't be read" }
    return cursor.use { c -> buildList { while (c.moveToNext()) add(read(c)) } }
  }

  private val localAccount: String? by lazy { if (Build.VERSION.SDK_INT >= 30) RawContacts.getLocalAccountType(context) else null }

  /** The parts of contacts that can be written, with the account they are in. */
  private fun ownRaws(): Map<Long, Account> =
    query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME), "${RawContacts.DELETED}=0") { c ->
      c.getLong(0) to Account(c.getString(1), c.getString(2))
    }.filter { (_, account) -> account.type in OWN_ACCOUNTS || account.type == localAccount }.toMap()

  override fun people(): List<Person> {
    val own = ownRaws().keys
    val found = LinkedHashMap<Long, Found>()
    // In the order of their rows, the oldest first: a contact's card is the same every time it is read.
    query(
      Data.CONTENT_URI,
      arrayOf(Data._ID, Data.CONTACT_ID, Data.RAW_CONTACT_ID, Data.LOOKUP_KEY, Data.STARRED, Data.DISPLAY_NAME_PRIMARY, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3),
      "${Data.MIMETYPE} IN (?,?,?,?,?)",
      arrayOf(StructuredName.CONTENT_ITEM_TYPE, PhoneRow.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE),
      Data._ID,
    ) { c ->
      val value = c.getString(7)?.trim().orEmpty()
      if (value.isNotEmpty()) {
        val mime = c.getString(6)
        val type = if (c.isNull(8)) null else c.getString(8).toIntOrNull()
        val entry = when (mime) {
          PhoneRow.CONTENT_ITEM_TYPE -> Entry(value, Phones.word(type, c.getString(9)))
          Email.CONTENT_ITEM_TYPE -> Entry(value, Emails.word(type, c.getString(9)))
          else -> null
        }
        found.getOrPut(c.getLong(1)) { Found(c.getString(3).orEmpty(), c.getInt(4) != 0, c.getString(5).orEmpty()) }.rows +=
          Row(c.getLong(0), c.getLong(2), mime, value, entry)
      }
    }
    return found.map { (id, f) ->
      val mine = f.rows.filter { it.raw in own }
      Person(id, f.lookupKey, card(f, f.rows), card(f, mine), mine.map { it.raw }.toSet())
    }.filter { it.card.title.isNotEmpty() }
  }

  private fun card(of: Found, rows: List<Row>): Card {
    fun first(mime: String) = rows.firstOrNull { it.mime == mime }?.value.orEmpty()
    fun entries(mime: String) = rows.filter { it.mime == mime }.mapNotNull { it.entry }
    return Card(
      first(StructuredName.CONTENT_ITEM_TYPE), first(Organization.CONTENT_ITEM_TYPE), first(Note.CONTENT_ITEM_TYPE), of.starred,
      entries(PhoneRow.CONTENT_ITEM_TYPE), entries(Email.CONTENT_ITEM_TYPE),
    ).tidy()
  }

  override fun read(): List<PhoneContact> = people().filter { it.editable }.map { it.toPhoneContact() }

  /** Where new contacts go: the account that the phone chose for them, else where most of them are, else only on the phone. */
  private fun accounts(): List<Account> {
    val chosen = if (Build.VERSION.SDK_INT >= 36) runCatching { RawContacts.DefaultAccount.getDefaultAccountForNewContacts(resolver).account }.getOrNull()?.let { Account(it.type, it.name) } else null
    val most = ownRaws().values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    return listOfNotNull(chosen, most, Account(null, null)).distinct()
  }

  override fun add(card: Card): Long {
    val accounts = accounts()
    accounts.forEachIndexed { i, account ->
      val ops = arrayListOf(
        newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_TYPE, account.type).withValue(RawContacts.ACCOUNT_NAME, account.name)
          .withValue(RawContacts.STARRED, if (card.starred) 1 else 0).build(),
      )
      fun insert(mime: String) = newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withValue(Data.MIMETYPE, mime)
      if (card.name.isNotEmpty()) ops += insert(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, card.name).build()
      if (card.company.isNotEmpty()) ops += insert(Organization.CONTENT_ITEM_TYPE).withValue(Organization.COMPANY, card.company).withValue(Organization.TYPE, Organization.TYPE_WORK).build()
      if (card.notes.isNotEmpty()) ops += insert(Note.CONTENT_ITEM_TYPE).withValue(Note.NOTE, card.notes).build()
      card.phones.forEach { ops += insert(PhoneRow.CONTENT_ITEM_TYPE).entry(it, Phones).build() }
      card.emails.forEach { ops += insert(Email.CONTENT_ITEM_TYPE).entry(it, Emails).build() }
      try {
        return ContentUris.parseId(checkNotNull(resolver.applyBatch(ContactsContract.AUTHORITY, ops)[0].uri))
      } catch (e: IllegalArgumentException) {
        // The phone doesn't take new contacts in this account.
        if (i == accounts.lastIndex) throw e
      }
    }
    error("There is no account for new contacts")
  }

  private fun ContentProviderOperation.Builder.entry(e: Entry, labels: Labels): ContentProviderOperation.Builder {
    val (type, label) = labels.type(e.label)
    // The same three columns for numbers and addresses.
    return withValue(Data.DATA1, e.value).withValue(Data.DATA2, type).withValue(Data.DATA3, label)
  }

  override fun change(contact: PhoneContact, card: Card) {
    val raws = contact.raws.sorted()
    val rows = query(
      Data.CONTENT_URI, arrayOf(Data._ID, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1),
      "${Data.RAW_CONTACT_ID} IN (${raws.joinToString()})", order = Data._ID,
    ) { c -> Row(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3)?.trim().orEmpty(), null) }
    val ops = arrayListOf<ContentProviderOperation>()
    fun row(id: Long) = ContentUris.withAppendedId(Data.CONTENT_URI, id)
    fun insert(mime: String) = newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, raws.first()).withValue(Data.MIMETYPE, mime)

    /** One text of a contact, in every part that has it: then all of them say the same. */
    fun text(mime: String, column: String, was: String, now: String) {
      if (was == now) return
      val held = rows.filter { it.mime == mime && it.value.isNotEmpty() }
      when {
        now.isEmpty() -> held.forEach { ops += newDelete(row(it.id)).build() }
        held.isEmpty() -> ops += insert(mime).withValue(column, now).build()
        else -> held.forEach { ops += newUpdate(row(it.id)).withValue(column, now).build() }
      }
    }
    text(StructuredName.CONTENT_ITEM_TYPE, StructuredName.DISPLAY_NAME, contact.card.name, card.name)
    text(Organization.CONTENT_ITEM_TYPE, Organization.COMPANY, contact.card.company, card.company)
    text(Note.CONTENT_ITEM_TYPE, Note.NOTE, contact.card.notes, card.notes)

    fun entries(mime: String, labels: Labels, was: List<Entry>, now: List<Entry>, key: (String) -> String) {
      val held = rows.filter { it.mime == mime }.groupBy { key(it.value) }
      val before = was.associateBy { key(it.value) }
      val after = now.associateBy { key(it.value) }
      before.keys.filter { it !in after }.forEach { k -> held[k].orEmpty().forEach { ops += newDelete(row(it.id)).build() } }
      after.forEach { (k, e) ->
        when {
          held[k] == null -> ops += insert(mime).entry(e, labels).build()
          e != before[k] -> held.getValue(k).forEach { ops += newUpdate(row(it.id)).entry(e, labels).build() }
        }
      }
    }
    entries(PhoneRow.CONTENT_ITEM_TYPE, Phones, contact.card.phones, card.phones, ::numberKey)
    entries(Email.CONTENT_ITEM_TYPE, Emails, contact.card.emails, card.emails, ::emailKey)
    if (ops.isNotEmpty()) resolver.applyBatch(ContactsContract.AUTHORITY, ops)
    if (card.starred != contact.card.starred) star(contact.id, card.starred)
  }

  /** Only the parts that are the person's own: what another app added to the contact is that app's. */
  override fun delete(contact: PhoneContact) {
    resolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(contact.raws.map { newDelete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, it)).build() }))
  }

  private fun star(contactId: Long, starred: Boolean) {
    val values = android.content.ContentValues().apply { put(Contacts.STARRED, if (starred) 1 else 0) }
    resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId), values, null, null)
  }

  override fun setStarred(person: Person, starred: Boolean) = star(person.id, starred)

  override fun calls(): List<LoggedCall> {
    val sims = sims()
    val cursor = resolver.query(
      CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "500").build(),
      arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.NUMBER_PRESENTATION, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME, CallLog.Calls.PHONE_ACCOUNT_ID),
      null, null, "${CallLog.Calls.DATE} DESC",
    ) ?: return emptyList()
    return cursor.use { c ->
      buildList {
        while (c.moveToNext()) {
          val kind = when (c.getInt(3)) {
            CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> CallKind.Incoming
            CallLog.Calls.OUTGOING_TYPE -> CallKind.Outgoing
            CallLog.Calls.MISSED_TYPE -> CallKind.Missed
            CallLog.Calls.REJECTED_TYPE -> CallKind.Rejected
            CallLog.Calls.BLOCKED_TYPE -> CallKind.Blocked
            CallLog.Calls.VOICEMAIL_TYPE -> CallKind.Voicemail
            else -> continue
          }
          val number = c.getString(1).takeIf { c.getInt(2) == CallLog.Calls.PRESENTATION_ALLOWED }.orEmpty()
          add(LoggedCall(c.getLong(0), number, kind, c.getLong(4), c.getLong(5), sims["${c.getString(6)}/${c.getString(7)}"]))
        }
      }
    }
  }

  /** The names of the SIMs, when there is more than one to tell apart. */
  private fun sims(): Map<String, String> = try {
    val telecom = context.getSystemService(TelecomManager::class.java)
    val accounts: List<PhoneAccountHandle> = telecom.callCapablePhoneAccounts
    if (accounts.size < 2) emptyMap()
    else accounts.associate { h -> "${h.componentName.let(ComponentName::flattenToString)}/${h.id}" to telecom.getPhoneAccount(h)?.label?.toString().orEmpty() }
  } catch (_: SecurityException) {
    emptyMap()
  }

  override fun deleteCalls(ids: List<Long>) {
    ids.chunked(200).forEach { resolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID} IN (${it.joinToString()})", null) }
  }

  /** The phone's note about missed calls goes once they have been seen here. Only the default phone app may do that. */
  @SuppressLint("MissingPermission") // The role is enough; lint only knows the permission.
  override fun markCallsSeen() {
    runCatching { context.getSystemService(TelecomManager::class.java).cancelMissedCallsNotification() }
  }
}
