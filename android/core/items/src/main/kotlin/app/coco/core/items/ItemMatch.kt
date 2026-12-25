package app.coco.core.items

import java.time.ZoneId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an item is searched by on the phone (docs/SHARED.md §2): one folded text per item, the same in core:store's
 * index, in every app's own local source and in [CocoQuery.matches]. Terms match as substrings of it.
 */
object ItemText {
  private val phoneish = Regex("^[+\\d\\-(). ]+$")

  /** Title, who (and its digits when it is a phone number), snippet, the full body when loaded, container name. */
  fun haystack(item: CocoItem, body: String? = null): String = buildString {
    append(TextFold.normalize(item.title)).append('\n')
    append(TextFold.normalize(item.who)).append('\n')
    phoneDigits(item.who)?.let { append(it).append('\n') }
    append(TextFold.normalize(item.snippet)).append('\n')
    if (!body.isNullOrEmpty() && body != item.snippet) append(TextFold.normalize(body)).append('\n')
    append(TextFold.normalize(item.containerName))
  }

  /** The last 10 digits of a phone-number-looking address (what a phone-number query term becomes), else null. */
  fun phoneDigits(s: String): String? {
    if (!phoneish.matches(s)) return null
    val digits = s.filter { it.isDigit() }
    if (digits.isEmpty()) return null
    return if (digits.length > 10) digits.takeLast(10) else digits
  }
}

/**
 * True when [item] satisfies every part of the query: each term occurs in [haystack] (see [ItemText.haystack]), each
 * `from:` in who, each `to:` in `data.to` (mail: `data.to_addr`; else who, for an item the user sent), each `with:` in
 * either, each `in:` in the container name, `is:unread`, `is:sent`/`is:received` (a mail draft is neither), the days of `after:`/`before:` in
 * [zone], and each extra key in the `data` field of that name (`account` falls back to the container name). An empty
 * query matches nothing.
 */
fun CocoQuery.matches(item: CocoItem, haystack: String = ItemText.haystack(item), zone: ZoneId = ZoneId.systemDefault()): Boolean {
  if (isEmpty) return false
  if (sent && (!item.fromMe || item.isMailDraft())) return false
  if (received && item.fromMe) return false
  if (after != null || before != null) {
    val (from, until) = dateRange(zone)
    if (from != null && item.date < from) return false
    if (until != null && item.date >= until) return false
  }
  if (with.isNotEmpty()) {
    val parties = folded(item.who) + "\n" + folded(item.dataString("to") ?: item.dataString("to_addr").orEmpty())
    if (!with.all { parties.hasParty(it) }) return false
  }
  if (terms.isNotEmpty() && !TextFold.matches(terms, haystack)) return false
  if (unread && !item.unread) return false
  if (from.isNotEmpty()) {
    val who = folded(item.who)
    if (!from.all { who.hasParty(it) }) return false
  }
  if (to.isNotEmpty()) {
    val raw = item.dataString("to") ?: item.dataString("to_addr") ?: item.who.takeIf { item.fromMe } ?: return false
    if (!to.all { folded(raw).hasParty(it) }) return false
  }
  if (`in`.isNotEmpty()) {
    val name = TextFold.normalize(item.containerName)
    if (!`in`.all { name.contains(it) }) return false
  }
  for ((key, values) in extra) {
    val raw = item.dataString(key) ?: item.containerName.takeIf { key == "account" } ?: return false
    val folded = TextFold.normalize(raw)
    if (!values.all { folded.contains(it) }) return false
  }
  return true
}

/**
 * Whether these items are searched for: they are in [container] (a line or account; null = any) and satisfy the query.
 * A container alone is a search too, of everything in it; with neither, nothing matches.
 */
fun CocoQuery.matchesIn(container: String?, item: CocoItem, haystack: String = ItemText.haystack(item), zone: ZoneId = ZoneId.systemDefault()): Boolean =
  if (container == null) matches(item, haystack, zone) else item.container == container && (isEmpty || matches(item, haystack, zone))

/** A mail draft: the person's own, but not sent (the server's `is:sent` is the SENT label). */
private fun CocoItem.isMailDraft(): Boolean = (data["labels"] as? JsonArray)?.any { (it as? JsonPrimitive)?.content == "DRAFT" } == true

private val numberMarks = Regex("[\\s+\\-().]")

/**
 * A `from:`, `to:` or `with:` value in a folded party, as the servers match it: a whole number written nationally
 * starts with a trunk 0 that the international form doesn't have.
 */
private fun String.hasParty(value: String): Boolean {
  if (contains(value)) return true
  val digits = value.replace(numberMarks, "")
  if (digits.length < 7 || !digits.all { it in '0'..'9' }) return false
  return contains(digits.trimStart('0').ifEmpty { digits }.takeLast(10))
}

/** An address or number as the contact filters look into it: folded, with a phone number's digits beside it. */
private fun folded(party: String) = TextFold.normalize(party) + "\n" + ItemText.phoneDigits(party).orEmpty()
