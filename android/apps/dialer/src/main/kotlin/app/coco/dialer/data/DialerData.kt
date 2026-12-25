package app.coco.dialer.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How the sync with the server stands. */
data class SyncStatus(val running: Boolean = false, val error: String? = null, val gone: Int = 0, val lastAt: Long = 0)

/** Everything the screens show and do. [scope] outlives them: what was started is finished. [account] is null while nobody is signed in. */
class DialerData(
  val phone: Phone,
  val scope: CoroutineScope,
  private val sync: ContactSync,
  private val account: () -> String?,
  val signedIn: StateFlow<Boolean>,
  /** Why the server ended the session, in a sentence; null when it didn't. */
  val ended: StateFlow<String?>,
  private val serverUrl: () -> String,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val _people = MutableStateFlow<PeopleIndex?>(null)
  /** Everyone in the phone, by name; null until they are read, and without the permission for it. */
  val people: StateFlow<PeopleIndex?> = _people.asStateFlow()

  private val _calls = MutableStateFlow<List<LoggedCall>?>(null)
  val calls: StateFlow<List<LoggedCall>?> = _calls.asStateFlow()

  private val _status = MutableStateFlow(SyncStatus())
  val status: StateFlow<SyncStatus> = _status.asStateFlow()

  private val reading = Mutex()

  fun readPeople() {
    if (phone.canReadContacts) _people.value = PeopleIndex(sortByName(phone.people()))
  }

  fun readCalls() {
    if (phone.canReadCalls) _calls.value = phone.calls()
  }

  suspend fun refresh() = reading.withLock {
    readPeople()
    readCalls()
  }

  /** Saves [card] as [person], or as a new contact, whose id it gives. */
  fun save(person: Person?, card: Card): Long? {
    val tidy = card.tidy()
    val raw = if (person == null) phone.add(tidy) else null.also { phone.change(person.toPhoneContact(), tidy) }
    readPeople()
    return if (raw == null) person?.id else _people.value?.people?.firstOrNull { raw in it.raws }?.id
  }

  fun delete(people: List<Person>) {
    people.filter { it.editable }.forEach { phone.delete(it.toPhoneContact()) }
    readPeople()
  }

  fun star(people: List<Person>, starred: Boolean) {
    people.filter { it.card.starred != starred }.forEach { phone.setStarred(it, starred) }
    readPeople()
  }

  fun deleteCalls(calls: List<RecentCall>) {
    phone.deleteCalls(calls.flatMap { r -> r.calls.map { it.id } })
    readCalls()
  }

  /** Makes the phone's contacts and the server's the same. True when it is done or there is nothing to do, false to try again later. */
  suspend fun syncContacts(manyGone: ManyGone = ManyGone.Ask): Boolean {
    val account = account() ?: return true
    if (!phone.canReadContacts) return true
    _status.update { it.copy(running = true) }
    return try {
      val gone = (sync.sync(account, manyGone) as? SyncResult.Gone)?.count ?: 0
      _status.value = SyncStatus(gone = gone, lastAt = clock())
      true
    } catch (e: CancellationException) {
      _status.update { it.copy(running = false) }
      throw e
    } catch (e: Exception) {
      _status.update { it.copy(running = false, error = e.reason(serverUrl())) }
      false
    }
  }

  /** Only what the screens say of it: what is synced stays known, for when the same person signs in again. */
  fun clearStatus() {
    _status.value = SyncStatus()
  }
}

/** Letters in the order of the phone's language, whatever else (numbers) after them. */
fun sortByName(people: List<Person>): List<Person> {
  val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
  return people.map { it to collator.getCollationKey(it.title) }
    .sortedWith(compareBy<Pair<Person, java.text.CollationKey>> { !it.first.title.first().isLetter() }.thenBy { it.second }).map { it.first }
}
