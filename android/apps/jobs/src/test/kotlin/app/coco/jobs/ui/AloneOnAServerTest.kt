package app.coco.jobs.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.Agent
import app.coco.jobs.data.DEADLINE
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.ItemData
import app.coco.jobs.data.Job
import app.coco.jobs.data.JobRef
import app.coco.jobs.data.Note
import app.coco.jobs.data.PREPARING
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.Today
import app.coco.jobs.data.TodayItem
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The app of somebody with a server and no assistant: the tracker, with everything assistants left behind kept. */
class AloneOnAServerTest : ScreenTest() {
  @Before fun nobody() {
    server.agents = server.agents.map { it.copy(revokedAt = 1_766_250_000_000) }
    // As left behind by an assistant.
    server.jobs["j1"] = Job(
      "j1", "Gardener", "Parks", status = PREPARING, verdict = "apply", verdictLine = "Fits you", priority = 5,
      notes = listOf(Note("n1", "Ask about the roses", createdAt = 1_766_200_000_000)), createdAt = 1_766_000_000_000,
    )
  }

  private fun start() {
    show { MainNavigation(toToday = toToday) }
    // The last tab says that there is nobody.
    waitFor("Settings")
  }
  private fun act(text: String) { waitFor(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

  @Test fun theJobsAreThoseOfATracker() {
    start()
    click("Jobs")
    waitFor("Gardener")
    waitFor("Saved 1")
    plain()
    click("Gardener")
    waitFor("I applied")
    waitFor("Ask about the roses")
    plain()
    act("I applied")
    waitFor("When did you apply?")
    act("Remind me to follow up")
    act("Save")
    rule.waitUntil(PATIENCE) { server.jobs.getValue("j1").status == SUBMITTED }
    assertNull(server.jobs.getValue("j1").followUpAt)
  }

  @Test fun peopleAreKeptAndAJobIsDeleted() {
    start()
    click("Jobs")
    click("Gardener")
    waitFor("I applied")
    scrollTo("Add a person")
    act("Add a person")
    waitFor("What they do there")
    rule.onNode(hasText("Name") and hasSetTextAction()).performTextInput("Sam")
    act("Save")
    rule.waitUntil(PATIENCE) { server.jobs.getValue("j1").contacts.map { it.name } == listOf("Sam") }
    waitFor("I applied")
    scrollTo("Sam")
    scrollTo("Delete this job")
    act("Delete this job")
    waitFor("Deleted")
    rule.waitUntil(PATIENCE) { "j1" !in server.jobs }
    waitFor("Saved 0")
  }

  @Test fun aDeadlineInTodayCountsTheDaysOfThisPhone() {
    server.today = Today(top = listOf(TodayItem("deadline:j1", DEADLINE, job = JobRef("j1", "Gardener", "Parks"), title = "Apply by tomorrow", data = ItemData(deadline = LocalDate.now().toString()))))
    start()
    act("Apply today")
    plain()
    rule.waitUntil(PATIENCE) { "GET reminders" in synchronized(server.calls) { server.calls.toList() } }
    act("I applied")
    waitFor("When did you apply?")
    act("Save")
    rule.waitUntil(PATIENCE) { server.jobs.getValue("j1").run { status == SUBMITTED && followUpAt!! > System.currentTimeMillis() } }
  }

  @Test fun offlineTheDaysToRemindOfStayAsTheyWere() = runBlocking<Unit> {
    server.jobs["j1"] = server.jobs.getValue("j1").copy(status = FOUND, deadline = "2027-01-05")
    data.refreshDue()
    server.offline = true
    data.refreshDue()
    assertEquals(listOf("2027-01-05"), data.due.value.map { it.deadline })
    data.clear()
    data.refreshDue()
    assertEquals(emptyList<Any>(), data.due.value)
  }

  @Test fun aTitleIsEnoughToAddOne() {
    start()
    click("Jobs")
    waitFor("Gardener")
    newJob.start()
    waitFor("A title or a company is enough")
    plain()
    rule.onNode(hasText("Title") and hasSetTextAction()).performTextInput("Florist")
    act("Add the job")
    waitFor("Added")
    waitFor("Florist")
    plain()
    assertEquals(listOf("Florist"), server.jobs.values.map { it.title }.filter { it != "Gardener" })
  }

  @Test fun whatWasSkippedIsStillFound() {
    server.jobs["j2"] = Job("j2", "Florist", "Roses", status = SKIPPED, statusReason = "Too far", createdAt = 1_766_000_000_000)
    start()
    click("Jobs")
    click("Skipped 1")
    waitFor("Too far")
  }

  @Test fun theAssistantsPageSaysWhatOneIsGoodFor() {
    show { AgentsScreen({}, {}) }
    waitFor("Prepare your CV")
    waitFor("Connect an assistant")
  }

  @Test fun aServerWithoutFiles_saysSo_insteadOfOfferingThem() {
    server.files = false
    show { PhotoCard("") }
    waitFor("Your server keeps no files")
    rule.onNodeWithText("Choose a photo").assertDoesNotExist()
  }

  @Test fun theFirstAssistantBringsControlBack() {
    start()
    click("Jobs")
    click("Gardener")
    waitFor("I applied")
    server.agents = listOf(Agent("a9", "Claude", listOf("work"), 1_766_300_000_000))
    rule.onNodeWithContentDescription("Back").performSemanticsAction(SemanticsActions.OnClick)
    waitFor("Control")
    click("Collected 1")
    waitFor("Fits you")
  }
}
