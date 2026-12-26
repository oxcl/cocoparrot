package app.coco.jobs.ui

import app.coco.jobs.data.Activity
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.LINK_ONLY
import app.coco.jobs.data.MAPS
import app.coco.jobs.data.SENT
import app.coco.jobs.data.SKIPPED
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobFormatTest {
  @Test fun aCardHasOneFactPerLineAndTheWholeVerdict() {
    assertEquals(
      JobLines("Yerevan or remote", "Salary unknown", "Found", null, "Apply", "Maps, Kotlin and a small team, which is what you asked for", emptyList()),
      jobLines(MAPS.summary()),
    )
    assertEquals(
      JobLines(null, null, "Found", null, null, null, listOf("Not judged yet", "An agent finds out the missing details")),
      jobLines(LINK_ONLY.summary()),
    )
    assertEquals("A job on example.com", jobTitle(LINK_ONLY.summary()))
    assertEquals("A job at Bakery", jobTitle(LINK_ONLY.copy(company = "Bakery").summary()))
    assertEquals("A job added as text", jobTitle(LINK_ONLY.copy(url = null).summary()))
  }

  @Test fun aReasonThatRepeatsTheVerdictIsSaidOnce() {
    val skipped = MAPS.copy(status = SKIPPED, verdict = "skip", verdictLine = "Too far", statusReason = "Too far")
    assertNull(statusReason(skipped.summary()))
    assertEquals("I know them", statusReason(skipped.copy(statusReason = "I know them").summary()))
  }

  @Test fun postingDatesAreInBothCalendars() {
    assertEquals("20 December\n29 Azar", postedText("2026-12-20", LocalDate.of(2026, 12, 23)))
    assertEquals("20 December 2026\n29 Azar 1405", postedText("2026-12-20", LocalDate.of(2027, 1, 2)))
  }

  @Test fun actionsAreOnlyForTheJobsTheyFit() {
    assertTrue(canSkip(MAPS.summary()))
    assertFalse(canSkip(SENT.summary()))
    assertFalse(canBringBack(SENT.summary()))
    assertTrue(canBringBack(MAPS.copy(status = SKIPPED).summary()))
  }

  @Test fun theFormSendsOnlyWhatChanged() {
    val before = factsOf(MAPS)
    assertEquals(JsonObject(emptyMap()), changedFacts(before, before))
    assertEquals(
      JsonObject(mapOf("title" to JsonPrimitive("Maps developer"), "deadline" to JsonNull, "url" to JsonNull)),
      changedFacts(before, before.copy(title = " Maps developer ", deadline = null, url = "")),
    )
    assertNull(changedFacts(before, before.copy(url = "nowhere")))
  }

  @Test fun aChangeIsShownFieldByFieldInWords() {
    fun row(before: String, after: String) = Activity(1, before = Json.parseToJsonElement(before).jsonObject, after = Json.parseToJsonElement(after).jsonObject)
    fun changes(row: Activity) = fieldChanges(row, true) { if (it == "e1") "Backend developer" else null }
    assertEquals(
      listOf(FieldChange("Status", "Found", "Skipped"), FieldChange("Reason", "Empty", "Too far")),
      changes(row("""{"status":"found","statusReason":""}""", """{"status":"skipped","statusReason":"Too far"}""")),
    )
    assertEquals(
      "what was added has no before, and its empty fields aren't worth a line",
      listOf(FieldChange("Text", null, "Likes maps"), FieldChange("About", null, IN_GENERAL)),
      changes(row("""{"deleted":true}""", """{"deleted":false,"text":"Likes maps","entryId":null,"angle":""}""")),
    )
    assertEquals(
      listOf(FieldChange("End", "Now", "March 2026"), FieldChange("Links", "Site\nhttps://example.org", "Empty"), FieldChange("Can be on my CV", "Yes", "No")),
      changes(row("""{"end":null,"links":[{"label":"Site","url":"https://example.org"}],"onCv":true}""", """{"end":"2026-03","links":[],"onCv":false}""")),
    )
    assertEquals(listOf(FieldChange("Text of the ad", "The text before", "Another text")), changes(row("""{"posting":"9f"}""", """{"posting":"1a"}""")))
    assertEquals(listOf(FieldChange("About", "Backend developer", "An entry")), changes(row("""{"entryId":"e1"}""", """{"entryId":"e2"}""")))
    assertEquals(emptyList<FieldChange>(), changes(Activity(1)))
  }

  @Test fun listsAreCleanAndALineBreakStartsARow() {
    assertEquals(listOf("a", "b"), cleanList(listOf(" a", "", "b ", "a")))
    assertEquals(listOf("x", "one", "two", "y"), withRow(listOf("x", "", "y"), 1, "one\ntwo"))
  }

  @Test fun smallThings() {
    assertEquals("CV Alex Example.pdf", cvName("Alex Example "))
    assertEquals("CV.pdf", cvName(""))
    assertEquals("CV Alex Example, Example Maps.pdf", cvName("Alex Example", "Example Maps "))
    assertEquals("Apply", verdictWord("apply"))
    assertNull(verdictWord(null))
    assertEquals(listOf("Lowest priority", "Top priority", null, null), listOf(1, 5, null, 9).map(::priorityWord))
    assertEquals("Found", jobStatus(FOUND).label)
  }
}
