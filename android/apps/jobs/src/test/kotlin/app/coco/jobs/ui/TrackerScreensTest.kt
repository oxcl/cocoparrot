package app.coco.jobs.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.coco.core.auth.AuthUser
import app.coco.core.auth.EndedSession
import app.coco.core.store.AndroidSqlDb
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.FOUND
import app.coco.jobs.data.Job
import app.coco.jobs.data.Moving
import app.coco.jobs.data.PhoneData
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.Tracker
import app.coco.jobs.data.TrackerDb
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app of somebody without an account, a server or an assistant. */
class TrackerScreensTest : ScreenTest() {
  private val tracker by lazy { Tracker({ AndroidSqlDb(context, "tracker.db", TrackerDb.VERSION, TrackerDb.SCHEMA, emptyMap()) }) }
  private val phone by lazy { PhoneData(tracker, scope) }

  private fun start(ended: EndedSession? = null) = show { CompositionLocalProvider(LocalData provides phone) { MainNavigation(toToday, ended) } }
  private fun add(job: Job) = runBlocking { tracker.add(job) }
  private fun job(id: String) = runBlocking { tracker.job(id) }
  private fun act(text: String) { waitFor(text); rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }
  private fun type(label: String, text: String) = rule.onNode(hasText(label) and hasSetTextAction()).performTextInput(text)
  private fun until(what: () -> Boolean) = rule.waitUntil(PATIENCE) { what() }

  /** None of these words means anything to somebody who has no assistant. */
  private fun plain() {
    val texts = rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    for (word in listOf("agent", "assistant", "judge", " run ", "Coco reads")) assertTrue("“$word” in $texts", texts.none { it.contains(word, ignoreCase = true) })
  }

  @Test fun theFirstThingToDoIsAddingAJobAndATitleIsEnough() {
    start()
    waitFor("Add your first job")
    plain()
    act("Add a job")
    waitFor("A title or a company is enough")
    plain()
    act("Add the job")
    waitFor("Write a title or a company first")
    type("Title", "Gardener")
    act("Add the job")
    waitFor("Added")
    waitFor("I applied")
    waitFor("What happened")
    plain()
    assertEquals(listOf("Gardener"), runBlocking { tracker.everything() }.map { it.title })
    assertNull(newJob.state.value)
  }

  @Test fun aSharedPageFillsTheFormIn() {
    newJob.start("https://example.com/jobs/7", "Baker at Bread")
    start()
    waitFor("https://example.com/jobs/7")
    waitFor("Baker at Bread")
    act("Add the job")
    until { runBlocking { tracker.everything() }.singleOrNull()?.url == "https://example.com/jobs/7" }
  }

  @Test fun theStatusIsChangedFromTheListAndApplyingAsksWhen() {
    add(Job("a", "Gardener", "Parks"))
    start()
    click("Jobs")
    val button = SemanticsMatcher("changes the status") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Change the status" }
    rule.waitUntil(PATIENCE) { rule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
    rule.onNode(button).performSemanticsAction(SemanticsActions.OnClick)
    waitFor("They want you.")
    plain()
    act("Applied")
    waitFor("When did you apply?")
    act("Remind me to follow up")
    act("Save")
    until { job("a").status == SUBMITTED }
    assertNull(job("a").followUpAt)
    waitFor("No saved jobs.")
  }

  @Test fun aDeadlineIsInTodayAndAnsweredThere() {
    add(Job("a", "Gardener", "Parks", deadline = LocalDate.now().toString()))
    start()
    act("Apply today")
    plain()
    act("I applied")
    waitFor("When did you apply?")
    act("Save")
    until { job("a").status == SUBMITTED }
    waitFor("Nothing is due")
    assertTrue(job("a").followUpAt!! > System.currentTimeMillis())
    act("Undo")
    until { job("a").status == FOUND }
  }

  @Test fun anEndedSessionSaysWhyAndTheAppGoesOn() {
    start(EndedSession(AuthUser(id = 1, username = "alex"), "This phone was removed."))
    waitFor("This phone was removed.")
    rule.onNodeWithText("Sign in").assertIsDisplayed()
    waitFor("Add your first job")
  }

  @Test fun whatDidNotGetToTheServerIsSaid() {
    var again = 0
    show { CompositionLocalProvider(LocalToServer provides ToServer(MutableStateFlow(Moving(2, "no route"))) { again++ }) { StillOnThisPhone() } }
    waitFor("2 jobs still only on this phone")
    click("Try again")
    assertEquals(1, again)
  }
}
