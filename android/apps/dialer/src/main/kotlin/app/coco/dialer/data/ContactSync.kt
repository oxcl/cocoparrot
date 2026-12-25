package app.coco.dialer.data

import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** A contact on this phone. [raws] are the parts of it in the phone's accounts (Google's, the phone's own) that can be written. */
data class PhoneContact(val id: Long, val lookupKey: String, val raws: Set<Long>, val card: Card)

/** The phone's side of the sync. */
interface PhoneBook {
  fun read(): List<PhoneContact>
  /** Adds a contact and gives its raw id. */
  fun add(card: Card): Long
  fun change(contact: PhoneContact, card: Card)
  fun delete(contact: PhoneContact)
}

/**
 * Which contact here is which one there, and what both were when they last agreed: [phone] as the phone had it, [server] as
 * the server had it in its version [rev]. They can differ: a phone doesn't take everything as it is written. [phone] null: they
 * were found to be the same person, but their cards aren't one yet.
 */
@Serializable
data class Link(val id: String, val raws: Set<Long>, val phone: Card?, val server: Card, val rev: Long)

/** What this phone knows of an [account] on the server up to its change number [since]. */
@Serializable
data class SyncState(val account: String = "", val since: Long = 0, val links: List<Link> = emptyList())

interface SyncStore {
  fun load(): SyncState
  fun save(state: SyncState)
}

/** What to do about many contacts that are gone from the phone at once. */
enum class ManyGone { Ask, Delete, PutBack }

sealed interface SyncResult {
  data object Done : SyncResult
  /** Everything else is synced; [count] contacts are gone from this phone and wait for [ManyGone]. */
  data class Gone(val count: Int) : SyncResult
}

/** What a sync will do, worked out from both sides without touching either. */
internal data class Plan(
  /** What stays agreed or is about to be. */
  val links: List<Link>,
  val changeOnPhone: List<Pair<PhoneContact, Card>>,
  val deleteOnPhone: List<PhoneContact>,
  /** From the server, new here. */
  val addToPhone: List<ServerContact>,
  /** To send; a new card's link is made once the server has it. */
  val uploads: List<Upload>,
  /** The raws of contacts that are new to the server, by their new id. */
  val fresh: Map<String, Set<Long>>,
  val gone: Int,
)

/**
 * Keeps the phone's contacts and the server's the same, in both directions. First the server's changes are read, then both
 * sides are merged and written. It can stop anywhere (no connection, the app killed): what was done isn't done twice, and
 * what wasn't is done the next time.
 */
class ContactSync(private val phone: PhoneBook, private val server: ContactServer, private val store: SyncStore) {
  private val lock = Mutex()

  /** [account] names the server and user: with another one everything starts over, and nobody's contacts are taken for deleted. */
  suspend fun sync(account: String, manyGone: ManyGone = ManyGone.Ask): SyncResult = lock.withLock {
    var held = 0
    // A contact changed there while this ran is refused once and right the next time.
    for (attempt in 1..4) {
      val old = store.load().let { if (it.account == account) it else SyncState(account) }
      val changes = LinkedHashMap<String, ServerContact>()
      var since = old.since
      do {
        val page = server.changes(since)
        page.changes.forEach { changes[it.id] = it }
        since = page.rev
      } while (page.more)

      val contacts = phone.read()
      val plan = plan(old, changes, contacts, manyGone)
      held = plan.gone

      plan.deleteOnPhone.forEach(phone::delete)
      plan.changeOnPhone.forEach { (contact, card) -> phone.change(contact, card) }
      val added = mutableListOf<Link>()
      for (c in plan.addToPhone) {
        added += Link(c.id, setOf(phone.add(c.card)), c.card, c.card, c.rev)
        // One by one: an added contact that isn't noted would look like a new one of the phone.
        store.save(old.copy(links = old.links.filter { l -> added.none { it.id == l.id } } + added))
      }
      var links = plan.links + added

      val touched = plan.deleteOnPhone.isNotEmpty() || plan.changeOnPhone.isNotEmpty() || plan.addToPhone.isNotEmpty()
      val now = (if (touched) phone.read() else contacts).flatMap { c -> c.raws.map { it to c } }.toMap()
      fun onPhone(raws: Set<Long>): PhoneContact? = raws.firstNotNullOfOrNull { now[it] }
      val waiting = plan.uploads.map { it.id }.toSet()
      // What still has to be sent stays marked as changed here: its last agreed card isn't today's.
      links = links.map { l -> if (l.id in waiting) l else onPhone(l.raws)?.let { l.copy(raws = it.raws, phone = it.card) } ?: l }
      store.save(SyncState(account, since, links))

      var stale = false
      for (batch in plan.uploads.chunked(50)) {
        val result = server.upload(batch)
        stale = stale || result.stale.isNotEmpty()
        val saved = result.saved.associate { it.id to it.rev }
        val sent = batch.associateBy { it.id }
        links = links.mapNotNull { l ->
          val rev = saved[l.id] ?: return@mapNotNull l
          val up = sent.getValue(l.id)
          if (up.deleted) null else onPhone(l.raws).let { Link(l.id, it?.raws ?: l.raws, it?.card ?: l.phone, up.card, rev) }
        } + batch.filter { it.id in saved && it.id in plan.fresh }.map { up ->
          val raws = plan.fresh.getValue(up.id)
          onPhone(raws).let { Link(up.id, it?.raws ?: raws, it?.card ?: up.card, up.card, saved.getValue(up.id)) }
        }
        store.save(SyncState(account, since, links))
      }
      if (!stale) break
    }
    if (held > 0) SyncResult.Gone(held) else SyncResult.Done
  }
}

private val Upload.card: Card get() = Card(name, company, notes, starred, phones, emails)

/**
 * This many gone at once isn't someone tidying up: an account was removed from the phone, or its contacts were cleared. A few
 * are only suspicious when hardly anything is left.
 */
internal fun looksWrong(gone: Int, known: Int): Boolean = (gone >= 10 && gone * 5 > known) || (gone >= 3 && gone * 10 > known * 9)

internal fun plan(old: SyncState, changes: Map<String, ServerContact>, contacts: List<PhoneContact>, manyGone: ManyGone): Plan {
  val links = mutableListOf<Link>()
  val changeOnPhone = mutableListOf<Pair<PhoneContact, Card>>()
  val deleteOnPhone = mutableListOf<PhoneContact>()
  val addToPhone = mutableListOf<ServerContact>()
  val uploads = mutableListOf<Upload>()
  val fresh = mutableMapOf<String, Set<Long>>()

  val linkOfRaw = old.links.flatMap { l -> l.raws.map { it to l } }.toMap()
  val met = mutableSetOf<String>()
  val unknown = mutableListOf<PhoneContact>()

  /** Both sides have it: they become the same card. */
  fun agree(link: Link, contact: PhoneContact, theirs: Card, rev: Long) {
    val card = merge(link.phone, contact.card, link.server, theirs)
    // What the phone wouldn't take the last time isn't written to it again and again.
    val phoneNeeds = link.phone == null || contact.card != link.phone || theirs != link.server
    if (phoneNeeds && card != contact.card) changeOnPhone += contact to card
    links += Link(link.id, contact.raws, link.phone, theirs, rev)
    if (card != theirs) uploads += Upload(link.id, rev, card)
  }

  for (contact in contacts) {
    val known = contact.raws.mapNotNull { linkOfRaw[it] }.distinct().filter { it.id !in met }
    val link = known.firstOrNull()
    if (link == null) {
      // All its links are met: a contact that was split in two. Its other half is a new one.
      unknown += contact
      continue
    }
    known.forEach { met += it.id }
    // Two contacts that the phone has joined into one: the other goes, everything of it is in this one.
    known.drop(1).forEach { other ->
      val change = changes[other.id]
      if (change?.deleted != true) {
        links += other
        uploads += Upload(other.id, change?.rev ?: other.rev, null)
      }
    }
    val change = changes[link.id]?.takeIf { it.rev != link.rev }
    when {
      change == null -> agree(link, contact, link.server, link.rev)
      !change.deleted -> agree(link, contact, change.card, change.rev)
      contact.card == link.phone -> deleteOnPhone += contact
      // Deleted there, but changed here since: it stays, and comes back there.
      else -> {
        links += link.copy(raws = contact.raws, rev = change.rev)
        uploads += Upload(link.id, change.rev, contact.card)
      }
    }
  }

  // The phone gave a contact new ids (its account was removed and came back): the same person is the same contact.
  val lost = old.links.filter { it.id !in met && changes[it.id]?.deleted != true }.groupBy { (it.phone ?: it.server).title.lowercase() }
  unknown.removeAll { contact ->
    val link = lost[contact.card.title.lowercase()]?.firstOrNull { it.id !in met && samePerson(it.phone ?: it.server, contact.card) }
    if (link != null) {
      met += link.id
      val now = changes[link.id]
      agree(link, contact, now?.card ?: link.server, now?.rev ?: link.rev)
    }
    link != null
  }

  val missing = old.links.filter { it.id !in met }
  val (alsoChanged, gone) = missing.filter { changes[it.id]?.deleted != true }.partition { l -> changes[l.id].let { it != null && it.rev != l.rev } }
  // Deleted here, but changed there since: it comes back.
  alsoChanged.forEach { addToPhone += changes.getValue(it.id) }
  val hold = manyGone == ManyGone.Ask && looksWrong(gone.size, old.links.size)
  gone.forEach { link ->
    if (manyGone == ManyGone.PutBack) addToPhone += link.server.let { c -> ServerContact(link.id, link.rev, false, c.name, c.company, c.notes, c.starred, c.phones, c.emails) }
    else {
      links += link
      if (!hold) uploads += Upload(link.id, link.rev, null)
    }
  }

  // New on either side. The same person on both is one contact.
  val incoming = changes.values.filter { c -> !c.deleted && old.links.none { it.id == c.id } }.toMutableList()
  val byTitle = incoming.groupBy { it.card.title.lowercase() }
  val taken = mutableSetOf<String>()
  for (contact in unknown) {
    if (contact.card.title.isEmpty()) continue
    val same = byTitle[contact.card.title.lowercase()]?.firstOrNull { it.id !in taken && samePerson(it.card, contact.card) }
    if (same != null) {
      taken += same.id
      agree(Link(same.id, contact.raws, null, same.card, same.rev), contact, same.card, same.rev)
    } else {
      val id = UUID.randomUUID().toString()
      uploads += Upload(id, 0, contact.card)
      fresh[id] = contact.raws
    }
  }
  addToPhone += incoming.filter { it.id !in taken }
  // Emptied on the phone, there is nothing to call it by: the server keeps what it was.
  uploads.removeAll { !it.deleted && it.card.title.isEmpty() }
  return Plan(links, changeOnPhone, deleteOnPhone, addToPhone, uploads, fresh, if (hold) gone.size else 0)
}
