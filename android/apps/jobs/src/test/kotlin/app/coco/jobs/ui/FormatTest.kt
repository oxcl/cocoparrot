package app.coco.jobs.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.coco.jobs.data.Documents
import app.coco.jobs.data.EDUCATION
import app.coco.jobs.data.Entry
import app.coco.jobs.data.EntryData
import app.coco.jobs.data.JOB
import app.coco.jobs.data.Link
import app.coco.jobs.data.PROJECT
import app.coco.jobs.data.SHOP
import app.coco.jobs.data.WRITING
import app.coco.jobs.data.reason
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatTest {
  @Test fun careerMonthsAreGregorianAndOtherDatesAreInBothCalendars() {
    assertEquals("April 2023 – now", period("2023-04", null))
    assertEquals("April 2023 – May 2024", period("2023-04", "2024-05"))
    assertNull(period(null, null))
    assertEquals("14 July 2026 · 23 Tir 1405", bothDates("2026-07-14"))
    assertEquals("17 December 2025 · 26 Azar 1404, 19:33", momentText(1_766_000_000_000, true, ZoneId.of("UTC"), Locale.ENGLISH))
  }

  @Test fun anEntrysFactsAreOnePerLine() {
    assertEquals("Backend developer", entryTitle(SHOP))
    assertEquals(listOf("Example Shop", "April 2023 – now", "Yerevan", "40 hours a week"), entryFacts(SHOP))
    val degree = Entry("e", EDUCATION, data = EntryData(degree = "BSc", field = "Physics", school = "Example University", location = "Yerevan", start = "2015-09", end = "2019", coursework = listOf("Optics", "Waves"), certificate = "received"))
    assertEquals("BSc, Physics", entryTitle(degree))
    assertEquals(listOf("Example University", "September 2015 – 2019", "Yerevan", "Coursework: Optics, Waves", "Certificate: received"), entryFacts(degree))
  }

  @Test fun currentJobsComeFirstThenTheLatest() {
    fun job(id: String, start: String, end: String?) = Entry(id, JOB, data = EntryData(organization = id, start = start, end = end))
    assertEquals(listOf("now", "new", "old"), sorted(listOf(job("old", "2015-01", "2016-01"), job("now", "2014-01", null), job("new", "2016-02", "2020-03"))).map { it.id })
  }

  @Test fun webAddressesAreCompleted() {
    assertEquals("https://example.org", webAddress(" example.org "))
    assertEquals("http://example.org/a", webAddress("http://example.org/a"))
    assertNull(webAddress("javascript:alert(1)"))
    assertNull(webAddress("ftp://example.org"))
    assertNull(webAddress("not an address"))
    assertEquals(listOf(Link("Site", "https://example.org")), cleanLinks(listOf(Link("Site ", "example.org"), Link())))
    assertEquals("source", cleanLinks(listOf(Link("Code", "example.org", "source")))!!.single().kind)
    assertNull(cleanLinks(listOf(Link("Site", ""))))
  }

  @Test fun marksForTheWebsiteAreLeftOut() {
    assertEquals("Made it twice as fast, for all.", plainWords("Made it **twice as fast**{hl}, for **all**."))
    assertEquals("2 ** 3", plainWords("2 ** 3"))
  }

  /** "[" and "]" stand around what is selected. */
  private fun mark(text: String, pen: String?): String? {
    val field = TextFieldValue(text.replace("[", "").replace("]", ""), TextRange(text.indexOf('['), text.indexOf(']') - 1))
    return marked(field, pen)?.let { it.text.substring(0, it.selection.min) + "[" + it.text.substring(it.selection.min, it.selection.max) + "]" + it.text.substring(it.selection.max) }
  }

  @Test fun selectedWordsAreMarked() {
    assertEquals("Made it [**twice as fast**{hl}] for all", mark("Made it [twice as fast ]for all", "hl"))
    assertEquals("the same pen again takes it off", "Made it [twice] for all", mark("Made it [**twice**{hl}] for all", "hl"))
    assertEquals("another takes its place", "Made it [**twice**{ul}] for all", mark("Made it **[twice]**{hl} for all", "ul"))
    assertEquals("marks don't lie in each other", "[**Made it twice**{circle}] for **all**{hl}", mark("[Made **it**{hl} twice] for **all**", "circle"))
    assertEquals("Made [it] twice", mark("Made **[it]**{b} twice", null))
    assertEquals("a mark ends with its line", "One [**two**{b}]\nthree", mark("One [two\nthr]ee", "b"))
    assertNull(mark("One[ ]two", "hl"))
    assertEquals(listOf(Mark(0, 3, "hl"), Mark(8, 11, "hl")), marksIn("**One**{hl} two **six**"))
  }

  @Test fun formsSayWhatIsMissing() {
    assertEquals("Enter the organization", checked(JOB, EntryData(title = "Developer"), "").second)
    assertEquals("Pick the month it ended", checked(JOB, EntryData(organization = "X", end = ""), "").second)
    assertEquals("It ends before it starts", checked(JOB, EntryData(organization = "X", start = "2024-02", end = "2024-01"), "").second)
    assertEquals("Hours a week must be a number", checked(JOB, EntryData(organization = "X"), "many").second)
    assertEquals(EntryData(organization = "X", weeklyHours = 7.5), checked(JOB, EntryData(organization = " X ", title = " ", school = "of another type"), "7,5").first)
    assertEquals("One of the links isn't a web address", checked(PROJECT, EntryData(title = "Map", links = listOf(Link("Code", "nowhere"))), "").second)
    assertEquals(EntryData(title = "Map", links = emptyList(), summary = "**Fast**{hl}", tags = listOf("Kotlin", "SQLite"), logo = "https://example.org/a.png"),
      checked(PROJECT, EntryData(title = "Map", summary = " **Fast**{hl} ", note = " ", tags = listOf("Kotlin", " SQLite", "", "Kotlin"), logo = "example.org/a.png"), "").first)
    assertEquals("The address of the logo must begin with https://", checked(WRITING, EntryData(title = "Post", logo = "http://example.org/a.png"), "").second)
    fun study(start: String?, end: String?) = checked(EDUCATION, EntryData(degree = "X", start = start, end = end), "").second
    assertEquals("It ends before it starts", study("2021-09", "2020"))
    assertNull(study("2021-09", "2021"))
    assertNull(study("2021", null))
    assertEquals("Enter the degree or course", checked(EDUCATION, EntryData(school = "X"), "").second)
    assertEquals("https://example.org/post", checked(WRITING, EntryData(title = "Post", link = "example.org/post"), "").first?.link)
  }

  @Test fun smallThings() {
    assertEquals("0:07", clockText(7))
    assertEquals("12:30", clockText(750))
    assertEquals("1.3 MB", sizeText(1_250_001))
    assertEquals("ab …", preview("ab cd", 3))
    assertEquals("a cut falls between words", "one two …", preview("one two three", 10))
    assertEquals("_letter.pdf", Documents.fileName("../letter.pdf").removePrefix("."))
    assertEquals("the server can't be reached", reason(IOException("Unable to resolve host")))
    assertEquals("Too long", reason(IllegalStateException("Too long")))
  }
}
