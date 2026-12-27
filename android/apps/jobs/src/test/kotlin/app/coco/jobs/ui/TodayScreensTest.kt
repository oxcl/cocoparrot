package app.coco.jobs.ui

import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import app.coco.jobs.MainActivity
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.GOT_REJECTED
import app.coco.jobs.data.MAPS
import app.coco.jobs.data.QUESTION
import app.coco.jobs.data.READY
import app.coco.jobs.data.REWRITE_ANSWER
import app.coco.jobs.data.REWRITE_LINE
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.TO_FOLLOW_UP
import app.coco.jobs.data.TO_PREPARE
import app.coco.jobs.data.TO_SAY
import app.coco.jobs.data.TO_SUBMIT
import app.coco.jobs.data.TO_WRITE_TO
import app.coco.jobs.data.Today
import app.coco.jobs.data.TodayItem
import app.coco.jobs.data.WORK_FAILED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config

/** The Today tab and everything done from it. */
class TodayScreensTest : ScreenTest() {
  @Before fun jobs() {
    server.jobs["j1"] = MAPS.copy(status = READY)
  }

  private fun today(vararg todo: TodayItem, top: List<TodayItem> = emptyList(), later: List<TodayItem> = emptyList(), updates: List<TodayItem> = emptyList()) {
    server.today = Today(top, todo.toList(), later.size, updates)
    server.later = later
    show { MainNavigation(toToday = toToday) }
    waitFor((top + todo + updates).firstOrNull()?.title ?: "Nothing to do")
  }

  /** It may have been scrolled to where the tabs float over it, so it is clicked and not touched. */
  private fun press(text: String) = rule.onNodeWithText(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
  private fun gone(text: String) = rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty() }
  private fun open(item: TodayItem) = rule.onNode(hasText(item.title, substring = true)).performSemanticsAction(SemanticsActions.OnClick)

  @Test fun withNothingToDoItSaysWhatWillBeHere() {
    today()
    rule.onNode(hasText("When there is something to write", substring = true)).assertExists()
  }

  @Test fun aCardOpensWhereItIsAndClosesAgain() {
    today(REWRITE_LINE, TO_SUBMIT)
    rule.onNodeWithText("Rewrite").assertExists()
    rule.onAllNodes(hasText("Kotlin developer for the maps team\nExample Maps")).onFirst().assertExists()
    rule.onNodeWithText("The draft").assertDoesNotExist()
    open(REWRITE_LINE)
    listOf("Made checkout survive traffic peaks", "What it rests on", "Moved the checkout to a queue.", "In your words", "Drop this line").forEach { rule.onNodeWithText(it).performScrollTo() }
    rule.onNodeWithText("Accept it as it is").assertDoesNotExist()
    rule.onNodeWithText("Save my words").assertIsNotEnabled()
    open(REWRITE_LINE)
    rule.onNodeWithText("The draft").assertDoesNotExist()
  }

  @Config(qualifiers = "w411dp-h480dp")
  @Test fun whatIsOpenedIsShownFromItsStartWhenTheOneAboveCloses() {
    today(REWRITE_LINE, TO_WRITE_TO, TO_FOLLOW_UP, TO_SUBMIT, updates = listOf(WORK_FAILED, GOT_REJECTED))
    open(REWRITE_LINE)
    scrollTo(TO_WRITE_TO.title)
    // Back a little, so that the end of the open card is on the screen above the next one.
    rule.onNode(theList).performTouchInput { swipe(center, center + Offset(0f, 100f), 1_000) }
    open(TO_WRITE_TO)
    gone("Drop this line")
    rule.onNode(hasText(TO_WRITE_TO.title)).assertIsDisplayed()
  }

  @Test fun wordsAreKeptWhileTheCardIsClosedAndSentFromIt() {
    today(REWRITE_LINE, TO_SUBMIT)
    open(REWRITE_LINE)
    rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("I kept the checkout up")
    scrollTo(TO_SUBMIT.title)
    open(TO_SUBMIT)
    scrollTo("What you wrote so far is kept.")
    open(REWRITE_LINE)
    rule.onNode(hasSetTextAction()).performScrollTo()
    press("Save my words")
    waitFor("Saved in your words")
    assertEquals("""{"text":"I kept the checkout up"}""", server.sent)
    gone(REWRITE_LINE.title)
    assertTrue(!drafts.forItem("t1").state.value.unsaved)
    server.today = Today(todo = listOf(REWRITE_LINE))
    click("Undo")
    waitFor("Undone")
    rule.onNode(hasSetTextAction() and hasText("I kept the checkout up")).assertExists()
  }

  @Test fun aFailurePutsTheCardBackWithTheWords() {
    today(REWRITE_LINE)
    open(REWRITE_LINE)
    rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("Made checkout survive traffic peaks")
    server.refusal = "This is the draft as it was. Say it in your own words"
    press("Save my words")
    waitFor("Not saved: This is the draft as it was")
    rule.onNode(hasSetTextAction() and hasText("Made checkout survive traffic peaks")).assertExists()
  }

  @Test fun anItemDoneElsewhereIsToldAndGone() {
    today(TO_WRITE_TO)
    open(TO_WRITE_TO)
    server.today = Today()
    press("I wrote to them already")
    waitFor("This is done already")
    waitFor("Nothing to do.")
  }

  @Test fun aDraftedAnswerIsAccepted() {
    today(REWRITE_ANSWER)
    open(REWRITE_ANSWER)
    rule.onNodeWithText("Leave this answer out").assertExists()
    press("Accept it as it is")
    waitFor("Accepted as it is")
    assertEquals("POST today/t2/accept", server.calls.last { it.startsWith("POST") })
  }

  @Test fun aQuestionIsAnsweredWithoutSayingWhereItBelongs() {
    today(QUESTION)
    open(QUESTION)
    rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("I ran the night shift")
    rule.onNodeWithText("Kept as material about").assertDoesNotExist()
    press("Save the answer")
    waitFor("Answer saved")
    assertEquals("""{"text":"I ran the night shift"}""", server.sent)
  }

  @Test fun submittingCopiesTheAnswersAndAsksBeforeItIsMarked() {
    today(TO_SUBMIT)
    open(TO_SUBMIT)
    listOf("31 January 2027", "Open on jobs.example.org", "Download the PDF", "Open the PDF", "Share the PDF").forEach { rule.onNode(hasText(it, substring = true)).performScrollTo() }
    fun copied() = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
    press("Copy")
    assertEquals("I walk a lot.", copied())
    rule.onNodeWithText("23 characters").assertExists()
    press("Copy the letter")
    assertEquals("Dear Example Maps team,", copied())
    press("jh-desk@example.org")
    assertEquals("jh-desk@example.org", copied())
    press("I submitted it")
    waitFor("Did you send the application?")
    assertEquals(READY, server.jobs.getValue("j1").status)
    click("Yes, I sent it")
    waitFor("Marked as submitted")
    assertEquals(SUBMITTED, server.jobs.getValue("j1").status)
  }

  @Test fun aMessageAndAFollowUpShowWhomToWriteTo() {
    today(TO_WRITE_TO, TO_FOLLOW_UP)
    open(TO_WRITE_TO)
    listOf("Gives talks about maps", "You both made a map", "https://example.org/robin").forEach { rule.onNodeWithText(it).performScrollTo() }
    press("Not needed")
    gone(TO_WRITE_TO.title)
    open(TO_FOLLOW_UP)
    rule.onNodeWithText("Submitted").performScrollTo()
    rule.onNodeWithText("Robin Example").performScrollTo()
    press("I followed up")
    gone(TO_FOLLOW_UP.title)
  }

  @Test fun aDraftedMessageIsSaidInOnesOwnWordsAndThenSent() {
    today(TO_SAY)
    open(TO_SAY)
    rule.onNodeWithText("Hi Robin, I applied. How do you test maps?").performScrollTo()
    rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("Hello Robin, how do you test?")
    press("Save my words")
    waitFor("Saved. Now send it to them")
    assertEquals("POST today/t5/write", server.calls.last { it.startsWith("POST") })
    waitFor("Your message")
    rule.onNodeWithText("The draft").assertDoesNotExist()
    rule.onNodeWithText("29 characters").performScrollTo()
    press("Copy the message")
    assertEquals("Hello Robin, how do you test?", context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
    rule.onNodeWithText("Open them on linkedin.com", substring = true).performScrollTo()

    press("Change it")
    rule.onNode(hasSetTextAction() and hasText("Hello Robin, how do you test?")).performScrollTo()
    press("Leave it as it was")
    waitFor("Your message")
    assertTrue(!drafts.forItem("t5").state.value.unsaved)
    press("I wrote to them")
    gone(TO_SAY.title)
  }

  @Test fun aMessageCanBeWrittenBeforeThereIsADraft() {
    today(TO_WRITE_TO.copy(data = TO_WRITE_TO.data.copy(drafting = true, reach = "")))
    open(TO_WRITE_TO)
    rule.onNode(hasText("Your assistant drafts a message", substring = true)).performScrollTo()
    press("I wrote to them already")
    gone(TO_WRITE_TO.title)
  }

  @Test fun preparingLeadsToTheJob() {
    today(TO_SUBMIT, top = listOf(TO_PREPARE))
    open(TO_PREPARE)
    click("Open the job")
    waitFor("Change status")
  }

  @Test fun comingBackFromAJobLeavesTheListWhereItWas() {
    val others = (1..6).map { TO_FOLLOW_UP.copy(id = "o$it", title = "Follow up number $it") }
    today(*others.toTypedArray(), TO_WRITE_TO)
    scrollTo(TO_WRITE_TO.title)
    open(TO_WRITE_TO)
    press("Open the job")
    waitFor("Change status")
    rule.onNodeWithContentDescription("Back").performClick()
    waitFor("Open the job")
    rule.onNodeWithText("Open the job").assertIsDisplayed()
  }

  @Test fun theNextOnesComeWithTheButton() {
    today(TO_WRITE_TO, later = listOf(TO_SUBMIT, TO_FOLLOW_UP))
    rule.onNodeWithText("2 more after these.").assertExists()
    open(TO_WRITE_TO)
    press("Not needed")
    waitFor("These are done.")
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText("2 more") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    click("2 more")
    waitFor(TO_SUBMIT.title)
    rule.onNode(hasText(TO_FOLLOW_UP.title)).assertExists()
  }

  @Test fun updatesAreReadAndTriedAgain() {
    today(updates = listOf(WORK_FAILED, GOT_REJECTED))
    rule.onNode(hasText("They chose somebody else", substring = true)).assertExists()
    rule.onNode(hasText("Research: the site can't be read", substring = true)).assertExists()
    press("Try again")
    waitFor("Started again")
    gone("Work failed")
    press("Got it")
    waitFor("Nothing to do.")
    // The card leaves at the press; the request follows it.
    rule.waitUntil(PATIENCE) { server.calls.count { it.startsWith("POST") } == 2 }
    assertEquals(listOf("POST today/t8/retry", "POST today/t9/done"), server.calls.filter { it.startsWith("POST") })
  }

  @Test fun aNotificationShowsTodayAndTakesNothingAway() {
    today(TO_SUBMIT)
    click("Jobs")
    waitFor("Example Maps")
    toToday.tryEmit(Unit)
    waitFor(TO_SUBMIT.title)
    open(TO_SUBMIT)
    press("Open the job")
    waitFor("Change status")
    click("Change the facts")
    waitFor("The facts")
    toToday.tryEmit(Unit)
    waitFor(TO_SUBMIT.title)
    rule.onNodeWithContentDescription("Back").performClick()
    waitFor("The facts")
  }

  @Test fun aNotificationsIntentIsNotTheLaunchersOwn() {
    val intent = MainActivity.today(context)
    assertNotEquals(Intent.ACTION_MAIN, intent.action)
    assertEquals(MainActivity::class.java.name, intent.component!!.className)
  }
}
