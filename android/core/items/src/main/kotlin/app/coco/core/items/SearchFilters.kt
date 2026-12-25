package app.coco.core.items

import java.time.LocalDate

/** The date chip: the days results may come from, in the person's time zone. */
sealed interface DateFilter {
  data object Today : DateFilter
  data object Last7Days : DateFilter
  data object Last30Days : DateFilter
  data object ThisYear : DateFilter
  /** Both days included. */
  data class Range(val from: LocalDate, val to: LocalDate) : DateFilter

  /** The first day of the filter and the first day after it (null = open), as `after:` and `before:` say them. */
  fun bounds(today: LocalDate): Pair<LocalDate, LocalDate?> = when (this) {
    Today -> today to null
    Last7Days -> today.minusDays(6) to null
    Last30Days -> today.minusDays(29) to null
    ThisYear -> today.withDayOfYear(1) to null
    is Range -> minOf(from, to) to maxOf(from, to).plusDays(1)
  }
}

enum class Direction { Sent, Received }

/** The contact chip: [name] is what the chip says, [value] the number or address the query asks for. */
data class FilterContact(val name: String, val value: String) {
  /** The `with:` value: a phone number as its last 10 digits (what the phone and the servers match), else as it is. */
  val queryValue: String
    get() {
      val digits = ItemText.phoneDigits(value)
      return (digits ?: value).replace("\"", "").trim()
    }
}

/** A phone line or a mail account: results from this one only. */
data class FilterContainer(val id: String, val name: String)

/**
 * The search filters picked as chips, kept apart from the typed text; [wire] is the one place the two become the query
 * every tier gets (docs/SHARED.md §2). The [container] is not part of the text: it goes beside it (`container=`).
 */
data class SearchFilters(
  val date: DateFilter? = null,
  val contact: FilterContact? = null,
  val direction: Direction? = null,
  val unread: Boolean = false,
  val container: FilterContainer? = null,
) {
  val isEmpty get() = date == null && contact == null && direction == null && !unread && container == null

  /** The filters as query words, then [typed] (last, so a quote left open in it can't swallow a filter). */
  fun wire(typed: String, today: LocalDate): String {
    val words = buildList {
      date?.bounds(today)?.let { (after, before) ->
        add("after:$after")
        if (before != null) add("before:$before")
      }
      contact?.queryValue?.takeIf { it.isNotEmpty() }?.let { add(if (it.any(Char::isWhitespace)) "with:\"$it\"" else "with:$it") }
      when (direction) {
        Direction.Sent -> add("is:sent")
        Direction.Received -> add("is:received")
        null -> Unit
      }
      if (unread) add("is:unread")
      typed.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }
    return words.joinToString(" ")
  }
}
