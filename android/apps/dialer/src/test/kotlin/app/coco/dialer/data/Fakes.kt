package app.coco.dialer.data

import java.io.IOException

/** A phone's contacts and calls in memory. Like a real one it doesn't keep everything as it was written: [keeps] is what comes back. */
class FakePhone(private val keeps: (Card) -> Card = { it }) : Phone {
  private var next = 1L
  val contacts = LinkedHashMap<Long, Card>()
  var log = listOf<LoggedCall>()
  var writes = 0
  override var canReadContacts = true
  override var canReadCalls = true

  @Synchronized override fun people() = contacts.map { (id, c) -> Person(id, "k$id", c, c, setOf(id)) }
  override fun read() = people().map { it.toPhoneContact() }
  @Synchronized override fun add(card: Card): Long = next++.also { contacts[it] = keeps(card); writes++ }
  @Synchronized override fun change(contact: PhoneContact, card: Card) { contacts[contact.raws.single()] = keeps(card); writes++ }
  @Synchronized override fun delete(contact: PhoneContact) { contacts -= contact.raws; writes++ }
  override fun setStarred(person: Person, starred: Boolean) { contacts[person.id] = contacts.getValue(person.id).copy(starred = starred) }
  override fun calls() = log
  override fun deleteCalls(ids: List<Long>) { log = log.filter { it.id !in ids } }
  override fun markCallsSeen() {}

  fun edit(name: String, change: (Card) -> Card) { contacts.entries.single { it.value.name == name }.let { it.setValue(change(it.value)) } }
  fun remove(name: String) { contacts.entries.removeAll { it.value.name == name } }
}

/** The server's rules (workers/dialer/src/contacts.ts): numbered changes, and no write over a change that the sender doesn't know. */
class FakeServer(private val page: Int = 3) : ContactServer {
  val contacts = LinkedHashMap<String, ServerContact>()
  private var rev = 0L
  /** Fails before the n-th request from now, or after having done it. */
  var failBefore = -1
  var failAfter = -1
  var uploads = 0
  val alive get() = contacts.values.filter { !it.deleted }

  private fun fail(count: Int) { if (count == 0) throw IOException("no connection") }

  override suspend fun changes(since: Long): ChangesPage {
    fail(failBefore--)
    val all = contacts.values.filter { it.rev > since }.sortedBy { it.rev }
    val shown = all.take(page)
    return ChangesPage(shown, shown.lastOrNull()?.rev ?: since, all.size > page)
  }

  override suspend fun upload(changes: List<Upload>): UploadResult {
    fail(failBefore--)
    val saved = mutableListOf<Saved>()
    val stale = mutableListOf<String>()
    changes.forEach { u ->
      if ((contacts[u.id]?.rev ?: 0) != u.base) stale += u.id
      else {
        uploads++
        contacts[u.id] = ServerContact(u.id, ++rev, u.deleted, u.name, u.company, u.notes, u.starred, u.phones, u.emails)
        saved += Saved(u.id, rev)
      }
    }
    fail(failAfter--)
    return UploadResult(saved, stale)
  }

  fun put(card: Card, id: String = "web${rev + 1}") {
    contacts[id] = ServerContact(id, ++rev, false, card.name, card.company, card.notes, card.starred, card.phones, card.emails)
  }
  fun edit(name: String, change: (Card) -> Card) = alive.single { it.name == name }.let { put(change(it.card), it.id) }
  fun remove(name: String) = alive.single { it.name == name }.let { contacts[it.id] = ServerContact(it.id, ++rev, deleted = true) }
}

class FakeStore : SyncStore {
  var state = SyncState()
  override fun load() = state
  override fun save(state: SyncState) { this.state = state }
}

fun card(name: String, vararg phones: String) = Card(name, phones = phones.map { Entry(it, "Mobile") })
