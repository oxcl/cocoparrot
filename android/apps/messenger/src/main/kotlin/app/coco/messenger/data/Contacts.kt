package app.coco.messenger.data

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.canReadContacts
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.groupOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Whose number it is, from the (name, number) pairs of the phone's contacts. The same number is written in several ways
 * ("077 123456", "+374 77 123456"), so two match when one, without its leading zeros, is the end of the other.
 */
class ContactNames(contacts: List<Pair<String, String>>) {
  private val byEnd = contacts.mapNotNull { (name, number) -> digits(number)?.let { it to name } }.groupBy { it.first.takeLast(SHORTEST) }

  fun of(address: String): String? {
    groupOf(address)?.let { people -> return people.joinToString(", ") { of(it) ?: it } }
    val wanted = digits(address) ?: return null
    val close = byEnd[wanted.takeLast(SHORTEST)].orEmpty()
    return (close.firstOrNull { it.first == wanted }
      ?: close.filter { (n, _) -> minOf(n.length, wanted.length) >= SHORTEST && (n.endsWith(wanted) || wanted.endsWith(n)) }.maxByOrNull { it.first.length })
      ?.second
  }

  private fun digits(number: String): String? =
    if (!canReceive(number)) null else number.filter { it.isDigit() }.trimStart('0').ifEmpty { null }

  private companion object {
    /** Shorter numbers are service numbers: only an equal one is the same. */
    const val SHORTEST = 7
  }
}

/** The names of the phone's contacts, kept current. Empty until the phone lets Coco read them. */
object Contacts {
  private val _names = MutableStateFlow<ContactNames?>(null)
  val names: StateFlow<ContactNames?> = _names.asStateFlow()
  private var observing = false
  private var loading: Job? = null

  /** On every start and return to the app: the permission may have been given meanwhile. */
  @Synchronized
  fun start(context: Context) {
    val app = context.applicationContext as CocoApp
    if (observing || !canReadContacts(app)) return
    observing = true
    app.contentResolver.registerContentObserver(
      ContactsContract.AUTHORITY_URI, true,
      object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = reload(app, settle = 1_000)
      },
    )
    reload(app, settle = 0)
  }

  /** A sync of the contacts reports many changes in a row: they are read once, after the last. */
  @Synchronized
  private fun reload(app: CocoApp, settle: Long) {
    loading?.cancel()
    loading = app.scope.launch {
      delay(settle)
      load(app)
    }
  }

  private fun load(context: Context): ContactNames? {
    try {
      _names.value = ContactNames(contactNumbers(context))
    } catch (e: Exception) {
      Log.w("Contacts", "Couldn't read the contacts", e)
    }
    return _names.value
  }

  /** The name for [address] right now (a notification can't wait), or [address] itself. */
  fun nameOf(context: Context, address: String): String =
    (names.value ?: if (canReadContacts(context)) load(context) else null)?.of(address) ?: address

  private fun contactNumbers(context: Context): List<Pair<String, String>> {
    val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
    val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Phone.NUMBER)
    val out = ArrayList<Pair<String, String>>()
    context.contentResolver.query(phone, columns, null, null, null)?.use { c ->
      while (c.moveToNext()) {
        val name = c.getString(0)?.trim().orEmpty()
        val number = c.getString(1)?.trim().orEmpty()
        if (name.isNotEmpty() && number.isNotEmpty()) out += name to number
      }
    }
    return out
  }
}

/** The contact's name for [address], or [address] itself. */
@Composable
fun contactName(address: String): String {
  val names by Contacts.names.collectAsStateWithLifecycle()
  return remember(names, address) { names?.of(address) ?: address }
}
