package app.coco.dialer.data

import app.coco.core.items.TextFold

/**
 * A contact as the app shows it: [card] is everything known of it, [own] what is in the parts that can be written ([raws]).
 * One that only another app made (WhatsApp) has none, and can't be edited or deleted here.
 */
data class Person(val id: Long, val lookupKey: String, val card: Card, val own: Card, val raws: Set<Long>) {
  val key: String get() = id.toString()
  val title: String get() = card.title.ifEmpty { "No name" }
  val editable: Boolean get() = raws.isNotEmpty()
  fun toPhoneContact() = PhoneContact(id, lookupKey, raws, own)
}

enum class CallKind { Incoming, Outgoing, Missed, Rejected, Blocked, Voicemail }

/** A line of the phone's call log. [number] is empty when it was hidden. */
data class LoggedCall(val id: Long, val number: String, val kind: CallKind, val time: Long, val seconds: Long, val sim: String? = null)

/** Calls with the same number and the same end that follow each other, the newest first: one row. */
data class RecentCall(val calls: List<LoggedCall>) {
  val last: LoggedCall get() = calls.first()
  val number: String get() = last.number
  val key: String get() = last.id.toString()
}

fun recents(calls: List<LoggedCall>, day: (Long) -> Any): List<RecentCall> {
  val rows = mutableListOf<MutableList<LoggedCall>>()
  for (call in calls) {
    val row = rows.lastOrNull()
    val before = row?.last()
    if (before != null && sameNumber(before.number, call.number) && before.kind == call.kind && day(before.time) == day(call.time)) row += call
    else rows += mutableListOf(call)
  }
  return rows.map(::RecentCall)
}

/** Whether two numbers reach the same phone, with or without the country. Short ones (112, *100#) only when they are equal. */
fun sameNumber(a: String, b: String): Boolean {
  val (x, y) = shortNumber(a) to shortNumber(b)
  return if (x.length >= 7 && y.length >= 7) x == y else numberKey(a) == numberKey(b)
}

/** Finds people by number, and by what is typed on the keypad or in the search field. */
class PeopleIndex(val people: List<Person>) {
  private val byNumber = HashMap<String, Person>().apply {
    people.forEach { p -> p.card.phones.forEach { putIfAbsent(keyOf(it.value), p) } }
  }
  private val words = people.map { p -> TextFold.normalize("${p.card.name} ${p.card.company}").split(SPACES).filter { it.isNotEmpty() } }
  private val keys = words.map { w -> w.map(::onKeys) }

  private fun keyOf(number: String) = shortNumber(number).takeIf { it.length >= 7 } ?: numberKey(number)

  fun byNumber(number: String): Person? = if (number.isEmpty()) null else byNumber[keyOf(number)]

  /** Whose numbers [digits] on the keypad mean: a name spelled with the keys' letters (5653 for "John") means all of theirs, then the numbers they are a part of. */
  fun byKeys(digits: String): List<Pair<Person, Entry>> {
    if (digits.isEmpty()) return emptyList()
    val byName = people.indices.filter { i -> digits.all { it in '2'..'9' } && spells(keys[i], digits) }
    val names = byName.toSet()
    val byPart = people.indices.filter { it !in names }
    return byName.flatMap { i -> people[i].card.phones.map { people[i] to it } } +
      byPart.flatMap { i -> people[i].card.phones.filter { has(it.value, digits) }.map { people[i] to it } }
  }

  /** Every word of [query] starts a word of the name or company, or is in an address; or it is a part of a number. */
  fun search(query: String): List<Person> {
    val terms = TextFold.normalize(query).split(SPACES).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return people
    val digits = dialled(TextFold.normalize(query))
    return people.filterIndexed { i, p ->
      terms.all { t -> words[i].any { it.startsWith(t) } || p.card.emails.any { t in it.value.lowercase() } } ||
        (digits != null && p.card.phones.any { has(it.value, digits) })
    }
  }

  private fun has(number: String, digits: String): Boolean {
    val whole = numberKey(number)
    return digits in whole || (digits.startsWith("0") && digits.length > 3 && digits.trimStart('0') in whole)
  }

  private companion object {
    val SPACES = Regex("[\\s._-]+")

    /** "johnsmi" starts at a word and may go on into the next. */
    fun spells(words: List<String>, digits: String): Boolean = words.indices.any { words.drop(it).joinToString("").startsWith(digits) }

    fun onKeys(word: String): String = word.map { c ->
      when (c) {
        in 'a'..'c' -> '2'
        in 'd'..'f' -> '3'
        in 'g'..'i' -> '4'
        in 'j'..'l' -> '5'
        in 'm'..'o' -> '6'
        in 'p'..'s' -> '7'
        in 't'..'v' -> '8'
        in 'w'..'z' -> '9'
        else -> c
      }
    }.joinToString("")
  }
}

/** [text] as a number to dial, null when it isn't one. */
fun dialled(text: String): String? =
  text.trim().takeIf { t -> t.count { it.isDigit() } >= 2 && t.all { it.isDigit() || it in " +()-./*#" } }?.let(::numberKey)
