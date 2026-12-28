package app.coco.jobs.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.navigation3.runtime.NavKey
import app.coco.jobs.OpenJob
import app.coco.jobs.data.Activity
import app.coco.jobs.data.ChatJob
import app.coco.jobs.data.Exchange
import app.coco.jobs.data.SKIPPED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The talk with Coco about all the jobs. */
class ChatScreenTest : ScreenTest() {
  private val opened = mutableListOf<NavKey>()
  private fun start() = show { ChatScreen({ opened += it }, {}) }
  private fun act(text: String) { waitFor(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }
  private fun say(text: String) {
    rule.onNode(hasSetTextAction()).performTextInput(text)
    rule.onNodeWithContentDescription("Send").performSemanticsAction(SemanticsActions.OnClick)
  }
  private fun did(id: Long, summary: String) = Activity(id, actor = "Coco", action = "job.status", summary = summary, jobId = "j$id", canUndo = true)

  @Test fun whatCocoDidIsShownWithItsWayBackAndTheJobs() {
    server.answers = { Exchange(it.id, it.text, "I skipped both.", did = listOf(did(1, "Skipped Gardener"), did(2, "Skipped Baker")), jobs = listOf(ChatJob("j1", "Gardener", "Parks", SKIPPED)), createdAt = 1_766_300_000_000) }
    start()
    waitFor("What should I do next?")
    say("Skip everything in Bern")
    waitFor("I skipped both.")
    waitFor("Skipped Baker")
    act("Gardener")
    assertEquals(listOf<NavKey>(OpenJob("j1")), opened)
    act("Undo all of it")
    rule.waitUntil(PATIENCE) { server.undone == listOf(2L, 1L) }
    waitFor("Undone")
  }

  @Test fun anIdeaIsSaidWithATap() {
    start()
    act("What should I do next?")
    waitFor("All right.")
    assertEquals(listOf("What should I do next?"), server.chat.map { it.said })
  }

  @Test fun whatIsNotSentIsInTheFieldAgain() {
    start()
    waitFor("What should I do next?")
    server.refusal = "Coco needs AI"
    say("Skip everything")
    waitFor("Not sent: Coco needs AI")
    rule.onNode(hasSetTextAction() and hasText("Skip everything")).assertExists()
    assertTrue(server.chat.isEmpty())
  }

  @Test fun anAnswerIsWaitedForAfterComingBack() {
    server.chat = listOf(Exchange("x", "How am I doing?", null, "Looking through your jobs", createdAt = 1_766_300_000_000))
    start()
    waitFor("Looking through your jobs…")
    server.chat = listOf(Exchange("x", "How am I doing?", "Two are ready.", createdAt = 1_766_300_000_000))
    waitFor("Two are ready.")
  }
}
