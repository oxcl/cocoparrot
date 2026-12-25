package app.coco.core.items

import java.time.LocalDate
import java.time.ZoneId

/**
 * The Coco query syntax, shared by every app and server (docs/SHARED.md §2; packages/items/fixtures/query.json is the
 * contract): free words and "quoted phrases" are terms; from:, to:, with: (either direction), in:, is:unread, is:sent,
 * is:received, after: and before: (a real `YYYY-MM-DD`, else a plain term) are filters; keys are case-insensitive and
 * take key:"two words"; a phone-number-looking term becomes its digits (last 10); other key:value pairs stay plain terms
 * unless the app lists the key in extraKeys. Everything is folded with [TextFold]. At most 8 terms.
 */
data class CocoQuery(
  val terms: List<String> = emptyList(),
  val from: List<String> = emptyList(),
  val to: List<String> = emptyList(),
  /** The other party, whichever direction. */
  val with: List<String> = emptyList(),
  val `in`: List<String> = emptyList(),
  val unread: Boolean = false,
  /** Written by the person / by the other party; both together match nothing. */
  val sent: Boolean = false,
  val received: Boolean = false,
  /** `YYYY-MM-DD`: from the start of that day in the person's time zone (the latest wins). */
  val after: String? = null,
  /** `YYYY-MM-DD`: up to, not including, the start of that day (the earliest wins). */
  val before: String? = null,
  val extra: Map<String, List<String>> = emptyMap(),
) {
  val isEmpty
    get() = terms.isEmpty() && from.isEmpty() && to.isEmpty() && with.isEmpty() && `in`.isEmpty() &&
      !unread && !sent && !received && after == null && before == null && extra.isEmpty()

  /** The instants of [after] (included) and [before] (not included) in [zone], epoch ms. */
  fun dateRange(zone: ZoneId): Pair<Long?, Long?> {
    fun start(day: String?) = day?.let { LocalDate.parse(it).atStartOfDay(zone).toInstant().toEpochMilli() }
    return start(after) to start(before)
  }

  /** Every folded word the query asks for anywhere (terms and filter values): for highlighting and local matching. */
  val words: List<String> get() = terms + from + to + with

  companion object {
    private const val MAX_TERMS = 8
    private val token = Regex("([A-Za-z]+):\"([^\"]*)\"|([A-Za-z]+):(\\S*)|\"([^\"]*)\"|(\\S+)")
    private val phoneish = Regex("^[+\\d\\-().]+$")
    private val spaces = Regex("\\s+")
    private val isoDay = Regex("\\d{4}-\\d{2}-\\d{2}")

    private fun day(value: String): String? =
      value.takeIf { isoDay.matches(it) && !it.startsWith("0000") && runCatching { LocalDate.parse(it) }.isSuccess }

    fun parse(raw: String, extraKeys: Collection<String> = emptyList()): CocoQuery {
      val terms = mutableListOf<String>()
      val from = mutableListOf<String>()
      val to = mutableListOf<String>()
      val with = mutableListOf<String>()
      val inn = mutableListOf<String>()
      val extra = linkedMapOf<String, MutableList<String>>()
      var unread = false
      var sent = false
      var received = false
      var after: String? = null
      var before: String? = null
      val extras = extraKeys.map { it.lowercase() }.toSet()
      for (m in token.findAll(raw)) {
        val g = m.groupValues
        val key = (g[1].ifEmpty { g[3] }).lowercase()
        val value = fold(if (g[1].isNotEmpty()) g[2] else g[4])
        if (key.isNotEmpty() && value.isNotEmpty()) {
          when {
            key == "from" -> { from += value; continue }
            key == "to" -> { to += value; continue }
            key == "with" -> { with += value; continue }
            key == "in" -> { inn += value; continue }
            key == "is" && value == "unread" -> { unread = true; continue }
            key == "is" && value == "sent" -> { sent = true; continue }
            key == "is" && value == "received" -> { received = true; continue }
            // A date that doesn't exist stays an ordinary word.
            key == "after" && day(value) != null -> { after = maxOf(after ?: value, value); continue }
            key == "before" && day(value) != null -> { before = minOf(before ?: value, value); continue }
            key in extras -> { extra.getOrPut(key) { mutableListOf() } += value; continue }
          }
        }
        when {
          g[5].isNotEmpty() || (m.value.startsWith("\"") && m.value.endsWith("\"")) -> fold(g[5]).takeIf { it.isNotEmpty() }?.let { terms += it }
          else -> term(fold(m.value))?.let { terms += it }
        }
      }
      return CocoQuery(terms.take(MAX_TERMS), from, to, with, inn, unread, sent, received, after, before, extra)
    }

    private fun fold(s: String) = TextFold.normalize(s).trim().replace(spaces, " ")

    private fun term(t: String): String? {
      if (t.isEmpty()) return null
      if (!phoneish.matches(t) || t.none { it.isDigit() }) return t
      val digits = t.filter { it.isDigit() }
      return if (digits.length > 10) digits.takeLast(10) else digits
    }
  }
}
