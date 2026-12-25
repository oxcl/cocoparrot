package app.coco.jobs.ui

import app.coco.jobs.data.Pay
import app.coco.jobs.data.SavedSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFormatTest {
  /** As in workers/jobs/test/control.spec.ts. */
  @Test fun titlesReadLikeASentence() {
    fun title(kinds: List<String>, workplace: String, countries: List<String>) = searchTitle(SavedSearch("s", kinds = kinds, workplace = workplace, countries = countries))
    assertEquals("Remote IT jobs anywhere in the world", title(listOf("IT"), "remote", emptyList()))
    assertEquals("Jobs that fit my profile in Germany", title(listOf(FITS_PROFILE), "any", listOf("Germany")))
    assertEquals("Remote IT jobs and others that fit my profile anywhere in the world", title(listOf("IT", FITS_PROFILE), "remote", emptyList()))
    assertEquals("Any jobs in Germany or the Netherlands", title(emptyList(), "any", listOf("Germany", "Netherlands")))
    assertEquals("On-site Data, DevOps or IT jobs in the United Kingdom", title(listOf("Data", "DevOps", "IT"), "on_site", listOf("United Kingdom")))
  }

  @Test fun aTitleOfTheOwnersComesFirst() = assertEquals("Dream job", searchTitle(SavedSearch("s", "Dream job", listOf("IT"))))

  @Test fun whatIsTypedFiltersWhatIsOffered() {
    assertEquals(listOf("Armenia"), offered("arm", COUNTRY_IDEAS, COUNTRIES))
    assertEquals("Germany", offered("Ger", COUNTRY_IDEAS, COUNTRIES).first())
    assertEquals(COUNTRY_IDEAS, offered(" ", COUNTRY_IDEAS, COUNTRIES))
    assertEquals(listOf("Armenia"), SearchForm(SavedSearch("s"), country = "armenia ").taken().search.countries)
  }

  @Test fun payIsReadInEitherWayOfWriting() {
    mapOf("48,000" to 48_000.0, "48.000" to 48_000.0, "48.108,60" to 48_108.6, "48,108.60" to 48_108.6, "1.250.000" to 1_250_000.0, "48 000" to 48_000.0, "17,5" to 17.5).forEach { (typed, amount) -> assertEquals(typed, amount, amountOf(typed)) }
    listOf("", "a lot", "0", "-5").forEach { assertNull(it, amountOf(it)) }
    assertEquals("€48,108.60 a year", payText(Pay(48_108.6, "EUR", "year")))
    assertEquals("CHF 50 an hour", payText(Pay(50.0, "CHF", "hour")))
  }

  @Test fun whatIsTypedIsTakenUpOnce() {
    val form = SearchForm.of(SavedSearch("s", kinds = listOf("IT"), pay = Pay(4_523.0, "EUR", "month"))).copy(kind = " it ", country = "Chile")
    assertEquals(SavedSearch("s", kinds = listOf("IT"), countries = listOf("Chile"), pay = Pay(4_523.0, "EUR", "month")), form.taken().search)
    assertEquals("The pay isn't a number", form.copy(amount = "a lot").problem())
  }

  @Test fun countriesAreKnownByTheirEnglishNames() = assertTrue(COUNTRIES.containsAll(COUNTRY_IDEAS))
}
