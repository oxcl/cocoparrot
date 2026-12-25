package app.coco.dialer.data

import kotlinx.serialization.Serializable

/** A number or an email address with what it is ("Mobile", "Work"). */
@Serializable
data class Entry(val value: String, val label: String = "")

/** What Coco keeps of a contact, the same on the phone, the server and the web. Everything else in it (its photo, address…) stays as it is on the phone. */
@Serializable
data class Card(
  val name: String = "",
  val company: String = "",
  val notes: String = "",
  val starred: Boolean = false,
  val phones: List<Entry> = emptyList(),
  val emails: List<Entry> = emptyList(),
) {
  /** What it is called where it has no name; empty when there is nothing to call it by. */
  val title: String get() = name.ifEmpty { company.ifEmpty { phones.firstOrNull()?.value ?: emails.firstOrNull()?.value ?: "" } }

  /** Trimmed and cut to what the server takes (workers/dialer/src/contacts.ts), and every number and address once. */
  fun tidy() = Card(
    name.trim().take(200).trim(), company.trim().take(200).trim(), notes.trim().take(10_000).trim(), starred,
    phones.tidy(::numberKey), emails.tidy(::emailKey),
  )
}

private fun List<Entry>.tidy(key: (String) -> String) =
  map { Entry(it.value.trim().take(200).trim(), it.label.trim().take(50).trim()) }.filter { it.value.isNotEmpty() }.distinctBy { key(it.value) }.take(50)

/** The same for a number however it is written: "077 12-34-56" and "07712 3456". */
fun numberKey(number: String): String =
  number.mapNotNull { c -> if (c.isDigit()) Character.digit(c, 10).digitToChar() else c.takeIf { it == '+' || it == '*' || it == '#' } }.joinToString("").ifEmpty { number }

fun emailKey(address: String): String = address.lowercase()

/**
 * What two sides made of the same card. Each is compared with what that side had when they last agreed ([mineBefore],
 * [theirsBefore]): a field only one side changed is that side's, one that both changed is [mine]. Numbers and addresses are
 * looked at one by one. Never agreed (null): nothing of either is lost.
 */
fun merge(mineBefore: Card?, mine: Card, theirsBefore: Card?, theirs: Card): Card {
  if (mineBefore == null || theirsBefore == null) return Card(
    mine.name.ifEmpty { theirs.name }, mine.company.ifEmpty { theirs.company },
    if (theirs.notes in mine.notes) mine.notes else if (mine.notes in theirs.notes) theirs.notes else mine.notes + "\n" + theirs.notes,
    mine.starred || theirs.starred,
    entries(emptyList(), mine.phones, emptyList(), theirs.phones, ::numberKey), entries(emptyList(), mine.emails, emptyList(), theirs.emails, ::emailKey),
  ).tidy()
  fun <T> field(of: (Card) -> T): T = if (of(mine) == of(mineBefore)) of(theirs) else of(mine)
  return Card(
    field(Card::name), field(Card::company), field(Card::notes), field(Card::starred),
    entries(mineBefore.phones, mine.phones, theirsBefore.phones, theirs.phones, ::numberKey),
    entries(mineBefore.emails, mine.emails, theirsBefore.emails, theirs.emails, ::emailKey),
  ).tidy()
}

private fun entries(mineBefore: List<Entry>, mine: List<Entry>, theirsBefore: List<Entry>, theirs: List<Entry>, key: (String) -> String): List<Entry> {
  if (mine == mineBefore) return theirs
  if (theirs == theirsBefore) {
    // Only mine changed; what the phone couldn't hold of theirs stays.
    val held = mineBefore.map { key(it.value) }.toSet()
    return mine + theirs.filter { e -> key(e.value) !in held && mine.none { key(it.value) == key(e.value) } }
  }
  val (wasMine, wasTheirs, isMine, isTheirs) = listOf(mineBefore, theirsBefore, mine, theirs).map { list -> list.associateBy { key(it.value) } }
  val kept = isMine.mapNotNull { (k, e) ->
    val changed = e != wasMine[k]
    val other = isTheirs[k]
    // Gone from their side: taken out there, unless it was changed or added here.
    if (other == null) e.takeIf { changed || k !in wasTheirs } else if (changed) e else other
  }
  return kept + isTheirs.filter { (k, e) -> k !in isMine && (k !in wasMine || e != wasTheirs[k]) }.values
}

/** Whether two cards that never met are the same person: the same name, and a number or an address in common unless one has none. */
fun samePerson(a: Card, b: Card): Boolean {
  if (a.title.isEmpty() || !a.title.equals(b.title, ignoreCase = true)) return false
  val (ways, others) = listOf(a, b).map { c -> c.phones.map { shortNumber(it.value) } + c.emails.map { emailKey(it.value) } }
  return ways.isEmpty() || others.isEmpty() || ways.any { it in others }
}

/** The end of a number, the same with and without its country ("077 123456", "+374 77 123456"). */
fun shortNumber(number: String): String = numberKey(number).trimStart('+', '0').takeLast(8)
