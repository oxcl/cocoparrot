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
import app.coco.jobs.data.Job
import app.coco.jobs.data.Note
import app.coco.jobs.data.PREPARING
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.SUBMITTED
import org.junit.Assert.assertEquals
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
    waitFor("Did you apply?")
    act("Yes, I applied")
    rule.waitUntil(PATIENCE) { server.jobs.getValue("j1").status == SUBMITTED }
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
    waitFor("Fits you")
  }
}
