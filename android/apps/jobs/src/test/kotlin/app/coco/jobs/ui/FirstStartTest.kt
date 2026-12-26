package app.coco.jobs.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.coco.core.auth.AuthUser
import app.coco.core.auth.EndedSession
import app.coco.core.ui.CocoTheme
import app.coco.jobs.JobsBrand
import org.junit.Assert.assertEquals
import org.junit.Test

/** The app while nobody is signed in. */
class FirstStartTest : ScreenTest() {
  /** With no more around it than the app gives it before anyone is signed in: no undo, no server's data. */
  private fun showPreviews(ended: EndedSession?, onSetUp: () -> Unit = {}) =
    rule.setContent { CocoTheme(JobsBrand) { CompositionLocalProvider(LocalNewJob provides newJob) { Previews(ended, onSetUp) } } }

  @Test fun everyTabSaysWhatItIsForAndLeadsToAServer() {
    var asked = 0
    showPreviews(null) { asked++ }
    listOf("Today" to "What needs you", "Jobs" to "Found for you", "Profile" to "What you have done", "Control" to "Your assistants").forEachIndexed { i, (tab, says) ->
      if (i > 0) click(tab)
      waitFor(says)
      scrollTo("Set up or sign in")
      rule.onNodeWithText("Set up or sign in").performSemanticsAction(SemanticsActions.OnClick) // the tabs float over the end of the list
      assertEquals(i + 1, asked)
      scrollTo(says)
    }
  }

  @Test fun aSessionTheServerEndedSaysWhyAndThatNothingUnsentIsLost() {
    var asked = 0
    newJob.start("https://example.net/jobs/5")
    showPreviews(EndedSession(AuthUser(id = 1, username = "alex"), "This phone was removed.")) { asked++ }
    waitFor("What you wrote and didn't send yet is kept on this phone.")
    rule.onNodeWithText("This phone was removed.").assertIsDisplayed()
    waitFor("A job is waiting to be added")
    rule.onNodeWithText("Sign in").performClick()
    assertEquals(1, asked)
  }
}
