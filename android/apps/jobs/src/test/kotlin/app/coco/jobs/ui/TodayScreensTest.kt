package app.coco.jobs.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.content.IntentCompat
import app.coco.jobs.MainActivity
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.CocoAtWork
import app.coco.jobs.data.CocoRests
import app.coco.jobs.data.GOT_REJECTED
import app.coco.jobs.data.MAPS
import app.coco.jobs.data.PdfLater
import app.coco.jobs.data.QUESTION
import app.coco.jobs.data.READY
import app.coco.jobs.data.REWRITE_ANSWER
import app.coco.jobs.data.REWRITE_LINE
import app.coco.jobs.data.SUBMITTED
import app.coco.jobs.data.TO_FOLLOW_UP
import app.coco.jobs.data.TO_MAIL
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
import org.robolectric.Shadows.shadowOf

/** The Today tab and everything done from it. */
class TodayScreensTest : ScreenTest() {
  @Before fun jobs() {
    server.jobs["j1"] = MAPS.copy(status = READY)
  }

  private fun today(vararg todo: TodayItem, top: List<TodayItem> = emptyList(), updates: List<TodayItem> = emptyList()) {
    server.today = Today(top, todo.toList(), updates)
    show { MainNavigation(toToday = toToday) }
    waitFor((top + todo + updates).firstOrNull()?.title ?: "Nothing to do")
  }

  /** It may have been scrolled to where the tabs float over it, so it is clicked and not touched. */
  private fun press(text: String) {
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 } // the last page may still be leaving
    rule.onNodeWithText(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
  }
  private fun gone(text: String) = rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty() }
  /** Opens its page from the list. */
  private fun open(item: TodayItem) {
    rule.onNode(hasText(item.title, substring = true)).performSemanticsAction(SemanticsActions.OnClick)
    waitFor("Open the job")
  }

  @Test fun withNothingToDoItSaysWhatWillBeHere() {
    today()
    rule.onNode(hasText("When there is something to write", substring = true)).assertExists()
  }

  @Test fun itSaysWhatCocoIsDoingAndWhatItWaitsFor() {
    server.today = Today(coco = CocoAtWork(listOf("Judging Engineer, Example Maps"), left = 2))
    show { MainNavigation(toToday = toToday) }
    waitFor("Judging Engineer, Example Maps")
    rule.onNodeWithText("2 more things to do after that").assertExists()
    // It comes in by itself while the owner looks.
    server.today = Today(listOf(), listOf(TO_SUBMIT), coco = CocoAtWork(left = 1, rests = CocoRests(1_798_400_000_000, "ai_used_up")))
    rule.mainClock.advanceTimeBy(16_000)
    waitFor("Your AI has reached its limit for now")
    rule.onNodeWithText(TO_SUBMIT.title, substring = true).assertExists()
  }

  @Test fun aCardOpensAPageThatTellsWhoTheyAreAndWhatIsNeeded() {
    today(REWRITE_LINE, TO_SUBMIT)
    rule.onNodeWithText("Rewrite").assertExists()
    rule.onAllNodes(hasText("Kotlin developer for the maps team\nExample Maps")).onFirst().assertExists()
    rule.onNodeWithText("The draft").assertDoesNotExist()
    open(REWRITE_LINE)
    waitFor("1 of 2")
    waitFor("Maps for hikers")
    listOf("Maps, Kotlin and a small team, which is what you asked for", "Yerevan or remote", "Made checkout survive traffic peaks", "What it rests on", "Moved the checkout to a queue.", "In your words", "Drop this line").forEach { rule.onNodeWithText(it).performScrollTo() }
    rule.onNodeWithText("Accept it as it is").assertDoesNotExist()
    rule.onNodeWithText("Save my words").assertIsNotEnabled()
    rule.onNodeWithText("Remote is fine").assertDoesNotExist()
    press("Tell me more")
    rule.onNodeWithText("Remote is fine").performScrollTo()
    press("Read the ad")
    waitFor("You write Kotlin.")
  }

  @Test fun whatIsDoneOrSkippedLeadsToTheNextAndTheLastBackToTheList() {
    today(TO_WRITE_TO, REWRITE_ANSWER, TO_FOLLOW_UP)
    open(TO_WRITE_TO)
    click("Skip for now")
    waitFor("2 of 3")
    // The same job as before: only what it is called, until one asks.
    rule.onNodeWithText("Maps for hikers").assertDoesNotExist()
    press("Tell me more")
    rule.onNodeWithText("Maps for hikers").performScrollTo()
    press("Accept it as it is")
    waitFor("I followed up")
    waitFor("2 of 2")
    rule.onNodeWithText("Skip for now").assertDoesNotExist()
    press("I followed up")
    waitFor("1 to do")
    rule.onNodeWithText(TO_WRITE_TO.title).assertExists()
  }

  @Test fun wordsAreKeptWhileThePageIsClosedAndSentFromIt() {
    today(REWRITE_LINE, TO_SUBMIT)
    open(REWRITE_LINE)
    rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("I kept the checkout up")
    rule.onNodeWithContentDescription("Back").performClick()
    waitFor("What you wrote so far is kept.")
    open(REWRITE_LINE)
    press("Save my words")
    waitFor("Saved in your words")
    assertEquals("""{"text":"I kept the checkout up"}""", server.sent)
    waitFor("I submitted it")
    assertTrue(!drafts.forItem("t1").state.value.unsaved)
    server.today = Today(todo = listOf(REWRITE_LINE))
    click("Undo")
    waitFor("Undone")
    waitFor("In your words")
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
    waitFor("Maps for hikers")
    listOf("31 January 2027", "Open on jobs.example.org", "Download the PDF", "Open the PDF", "Share the PDF", "Expected pay (required)", "it may ask for more").forEach { rule.onNode(hasText(it, substring = true)).performScrollTo() }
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

  @Test fun anApplicationByMailOpensWrittenInTheMailApp() {
    today(TO_MAIL)
    open(TO_MAIL)
    listOf("jobs@example.org", "Engineer, Alex Example", "Hi,\n\nI built a map.", "Download the PDF", "I sent it").forEach { rule.onNodeWithText(it).performScrollTo() }
    press("Open it in my mail app")
    waitFor("Open it again")
    val mail = shadowOf(context.applicationContext as Application).nextStartedActivity
    assertEquals(Intent.ACTION_SEND, mail.action)
    assertEquals("only mail apps are asked", "mailto:", mail.selector!!.dataString)
    assertEquals(listOf("jobs@example.org"), mail.getStringArrayExtra(Intent.EXTRA_EMAIL)!!.toList())
    assertEquals("Engineer, Alex Example" to "Hi,\n\nI built a map.", mail.getStringExtra(Intent.EXTRA_SUBJECT) to mail.getStringExtra(Intent.EXTRA_TEXT))
    val file = IntentCompat.getParcelableExtra(mail, Intent.EXTRA_STREAM, Uri::class.java)!!
    assertEquals("%PDF", context.contentResolver.openInputStream(file)!!.use { it.readBytes().decodeToString() })
    press("I sent it")
    waitFor("Did you send the application?")
  }

  @Test fun aResumeThatIsBeingMadeAppearsByItself() {
    today(TO_MAIL.copy(data = TO_MAIL.data.copy(pdf = null, pdfLater = PdfLater(soon = true, says = "The PDF is being made."))))
    open(TO_MAIL)
    rule.onNodeWithText("The PDF is being made.").performScrollTo()
    rule.onNodeWithText("Open it in my mail app").assertIsNotEnabled()
    server.today = Today(todo = listOf(TO_MAIL))
    rule.mainClock.advanceTimeBy(6_000)
    waitFor("Download the PDF")
    gone("The PDF is being made.")
  }

  @Test fun aMessageAndAFollowUpShowWhomToWriteTo() {
    today(TO_WRITE_TO, TO_FOLLOW_UP)
    open(TO_WRITE_TO)
    listOf("Gives talks about maps", "You both made a map", "https://example.org/robin").forEach { rule.onNodeWithText(it).performScrollTo() }
    press("Not needed")
    waitFor("I followed up")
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
    rule.onNode(hasText("A message is drafted for you next", substring = true)).performScrollTo()
    press("I wrote to them already")
    gone(TO_WRITE_TO.title)
  }

  @Test fun preparingLeadsToTheJob() {
    today(TO_SUBMIT, top = listOf(TO_PREPARE))
    open(TO_PREPARE)
    press("Open the job")
    waitFor("Change status")
  }

  @Test fun comingBackFromAPageLeavesTheListWhereItWas() {
    val others = (1..6).map { TO_FOLLOW_UP.copy(id = "o$it", title = "Follow up number $it") }
    today(*others.toTypedArray(), TO_WRITE_TO)
    scrollTo(TO_WRITE_TO.title)
    open(TO_WRITE_TO)
    rule.onNodeWithContentDescription("Back").performClick()
    waitFor("7 to do")
    rule.onNodeWithText(TO_WRITE_TO.title).assertIsDisplayed()
  }

  @Test fun oneThatIsLeftUndoneHoldsNothingBack() {
    today(TO_WRITE_TO, QUESTION, REWRITE_LINE, TO_SUBMIT, TO_FOLLOW_UP.copy(id = "t20", title = "Ask the first"), TO_FOLLOW_UP.copy(id = "t21", title = "Ask the second"), TO_FOLLOW_UP)
    rule.onNodeWithText("7 to do").assertExists()
    scrollTo(TO_FOLLOW_UP.title)
    open(TO_FOLLOW_UP)
    press("Not needed")
    waitFor("6 to do")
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
