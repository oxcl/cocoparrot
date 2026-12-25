package app.coco.jobs.ui

import app.coco.jobs.data.Pay
import app.coco.jobs.data.SavedSearch
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlinx.serialization.Serializable

// Searches in words, and what the steps of a new one hold. The server and the web say the same (workers/jobs/src/searches.ts).

/** A kind of work of its own: whatever the profile qualifies for. The server knows it by these words. */
const val FITS_PROFILE = "Anything that fits my profile"

/** Offered to choose from; anything else can be typed. */
val KIND_IDEAS = listOf(FITS_PROFILE, "IT", "Software developer", "Web developer", "Android developer", "DevOps", "System administrator", "Data", "IT support")
val COUNTRY_IDEAS = listOf("Germany", "Netherlands", "Austria", "Switzerland", "Belgium", "Sweden", "United Kingdom", "Canada", "United States")
val LANGUAGE_IDEAS = listOf("English", "German")
val WORKPLACES = listOf("any" to "Remote or on site", "remote" to "Only remote", "on_site" to "Only on site")
val CURRENCIES = listOf("EUR", "USD", "GBP", "CHF", "SEK", "NOK", "DKK", "PLN", "CZK", "CAD", "AUD")
val PERIODS = listOf("year" to "a year", "month" to "a month", "hour" to "an hour")

/** Every country by its English name, to complete what is typed. */
val COUNTRIES: List<String> by lazy { Locale.getISOCountries().map { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }.sorted() }

/** "Berlin, Hamburg or Köln". */
fun listed(items: List<String>): String = if (items.size < 2) items.joinToString("") else "${items.dropLast(1).joinToString(", ")} or ${items.last()}"

private fun inCountry(name: String) = if (name.startsWith("United ") || name == "Netherlands" || name == "Philippines") "the $name" else name

fun whereText(countries: List<String>): String = if (countries.isEmpty()) "anywhere in the world" else "in ${listed(countries.map(::inCountry))}"

/** "Remote IT jobs anywhere in the world". */
fun searchSentence(s: SavedSearch): String {
  val how = when (s.workplace) { "remote" -> "remote"; "on_site" -> "on-site"; else -> "" }
  val named = s.kinds - FITS_PROFILE
  val fits = when { named.size == s.kinds.size -> ""; named.isEmpty() -> "that fit my profile"; else -> "and others that fit my profile" }
  val what = listOf(if (s.kinds.isEmpty()) "any" else "", how, listed(named), "jobs", fits).filter { it.isNotEmpty() }.joinToString(" ")
  return "${what.replaceFirstChar { it.uppercase(Locale.ROOT) }} ${whereText(s.countries)}"
}

/** What a search is called: as the owner said, or else by what it looks for. */
fun searchTitle(s: SavedSearch): String = s.title.ifEmpty { searchSentence(s) }

fun payText(pay: Pay): String {
  val sign = when (pay.currency) { "EUR" -> "€"; "USD" -> "$"; "GBP" -> "£"; else -> "${pay.currency} " }
  return "$sign${figure(pay.amount, grouped = true)} ${PERIODS.firstOrNull { it.first == pay.per }?.second ?: pay.per}"
}

private fun figure(amount: Double, grouped: Boolean): String =
  DecimalFormat(if (grouped) "#,##0" else "0", DecimalFormatSymbols(Locale.ENGLISH)).apply { if (amount % 1 != 0.0) { minimumFractionDigits = 2; maximumFractionDigits = 2 } }.format(amount)

/** What a job has to have, each in a few words. */
fun mustHaves(s: SavedSearch): List<String> = listOfNotNull(
  s.pay?.let { "At least ${payText(it)}" },
  s.languages.ifEmpty { null }?.let { "Work in ${listed(it)}" },
  "The employer sponsors a visa".takeIf { s.sponsor },
)

private val THOUSANDS = Regex("[.,](?=\\d{3}(\\D|$))")

/** The number that was typed, in the English or the German way: 48,000 and 48.000 are thousands, 48,5 and 48.5 aren't. Null when it is none. */
fun amountOf(typed: String): Double? = typed.filterNot { it.isWhitespace() }.replace(THOUSANDS, "").replace(',', '.').toDoubleOrNull()?.takeIf { it >= 1 && it <= 100_000_000 }

enum class SearchStep(val question: String, val label: String) {
  KIND("What kind of work?", "Kind of work"),
  WHERE("Where?", "Where"),
  MUST("What must it have?", "It must have"),
  CHECK("Is this right?", ""),
}

/** What the steps hold: the [search] so far, and what is typed but not taken up yet. */
@Serializable
data class SearchForm(
  val search: SavedSearch,
  val amount: String = "",
  val currency: String = "EUR",
  val per: String = "year",
  val kind: String = "",
  val country: String = "",
  val language: String = "",
) {
  fun with(pay: Pay) = copy(amount = figure(pay.amount, grouped = false), currency = pay.currency, per = pay.per)

  /** With what was typed taken up, as leaving a step does. */
  fun taken(): SearchForm = copy(
    search = search.copy(kinds = search.kinds.plusTyped(kind), countries = search.countries.plusTyped(COUNTRIES.firstOrNull { it.equals(country.trim(), ignoreCase = true) } ?: country), languages = search.languages.plusTyped(language), pay = amountOf(amount)?.let { Pay(it, currency, per) }, title = search.title.trim(), note = search.note.trim()),
    kind = "", country = "", language = "",
  )

  fun problem(): String? = if (amount.isNotBlank() && amountOf(amount) == null) "The pay isn't a number" else null

  companion object {
    fun of(search: SavedSearch) = SearchForm(search).let { f -> search.pay?.let(f::with) ?: f }
  }
}

/** The list with [typed] at its end, unless it is there already. */
fun List<String>.plusTyped(typed: String): List<String> = typed.trim().let { t -> if (t.isEmpty() || any { it.equals(t, ignoreCase = true) }) this else this + t }

/** What there is to choose from: all [ideas], or while something is typed what matches it, also of [complete], names that begin with it first. */
fun offered(typed: String, ideas: List<String>, complete: List<String>): List<String> {
  val query = typed.trim()
  val all = (if (query.isEmpty()) ideas else ideas + complete).distinctBy { it.lowercase() }
  return if (query.isEmpty()) all else all.filter { it.contains(query, ignoreCase = true) }.sortedBy { !it.startsWith(query, ignoreCase = true) }.take(6)
}
