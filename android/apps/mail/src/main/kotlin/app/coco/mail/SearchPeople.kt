package app.coco.mail

import app.coco.core.items.FilterContact
import app.coco.core.items.TextFold
import app.coco.core.search.SearchPerson

/**
 * The people this phone knows from its mail: the named senders of the cached messages ("Name <a@b.c>", newest first),
 * without the person's own addresses. For the contact chip and, with an AI search, for the server to find names in.
 */
fun knownSenders(senders: List<String>, own: List<String>): List<SearchPerson> {
  val mine = own.map { it.lowercase() }.toSet()
  val byName = LinkedHashMap<String, LinkedHashSet<String>>()
  for (from in senders) {
    val address = emailOf(from)
    if ('@' !in address || address in mine) continue
    byName.getOrPut(senderName(from)) { LinkedHashSet() } += address
  }
  return byName.map { (name, addresses) -> SearchPerson(name, addresses.toList()) }
}

/** The people whose name or address has [text] in it, one line per address. */
fun contactSuggestions(people: List<SearchPerson>, text: String, limit: Int = 50): List<FilterContact> {
  val wanted = TextFold.normalize(text)
  return people.asSequence()
    .flatMap { p -> p.addresses.asSequence().map { FilterContact(p.name, it) } }
    .filter { wanted.isEmpty() || TextFold.normalize(it.name).contains(wanted) || TextFold.normalize(it.value).contains(wanted) }
    .distinctBy { it.value }
    .take(limit)
    .toList()
}
