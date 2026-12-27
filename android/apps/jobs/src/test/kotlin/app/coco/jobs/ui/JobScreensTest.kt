package app.coco.jobs.ui

import android.content.ClipboardManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.coco.jobs.EditJob
import app.coco.jobs.EditNote
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.Activity
import app.coco.jobs.data.Agent
import app.coco.jobs.data.LINK_ONLY
import app.coco.jobs.data.MAPS
import app.coco.jobs.data.READY
import app.coco.jobs.data.SKIPPED
import app.coco.jobs.data.Run
import app.coco.jobs.data.SENT
import app.coco.jobs.data.IT_REMOTE
import app.coco.jobs.data.Pay
import app.coco.jobs.data.PayHint
import app.coco.jobs.data.SavedSearch
import app.coco.jobs.data.Search
import app.coco.jobs.data.SkippedJob
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Jobs and Control tabs and everything they lead to. */
@OptIn(ExperimentalTestApi::class)
class JobScreensTest : ScreenTest() {
  @Before fun jobs() {
    listOf(MAPS, SENT, LINK_ONLY).forEach { server.jobs[it.id] = it }
    server.history = listOf(
      Activity(8, 1_766_300_000_000, "owner", "job.status", "skipped", "Skipped Dull job", "j1", canUndo = true, before = fields("status" to "found"), after = fields("status" to "skipped")),
      MAPS.activity.single(),
    )
    server.runs["r1"] = Run("r1", "Morning searcher", "2026-12-20 morning", "Morning search", 1, 2, 40, 1, listOf(SkippedJob("Tester", "Example Soap", reason = "No Kotlin")), "The board was slow")
    server.search = Search(listOf(IT_REMOTE), companies = listOf("Example Maps"), payHints = listOf(PayHint("Germany", Pay(48_108.6, "EUR", "year"), "Starting minimum")))
  }

  private fun fields(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })

  private fun app(tab: String) {
    show { MainNavigation(toToday = toToday) }
    rule.onNodeWithText(tab).performClick()
    // The jobs here have no application yet but one, which was sent.
    if (tab == "Jobs") {
      waitFor("Applications 1")
      waitFor("Example Bank")
      waitFor("Collected ")
      rule.onNode(hasText("Collected ", substring = true)).performClick()
    }
  }

  @Test fun theListShowsEveryFactAndIsNarrowedByChips() {
    app("Jobs")
    waitFor("Kotlin developer for the maps team")
    rule.onNode(hasText("20 December", substring = true)).assertExists()
    rule.onNodeWithText("Example Maps").assertExists()
    listOf("Yerevan or remote", "Salary unknown", "Found", "Apply", "Maps, Kotlin and a small team, which is what you asked for").forEach {
      rule.onNode(hasText("Kotlin developer for the maps team") and hasText(it)).assertExists()
    }
    click("Applications 1")
    waitFor("Example Bank")
    rule.onNodeWithText("Example Maps").assertDoesNotExist()
  }

  @Test fun searchingFindsJobsAndLeavingItShowsAllAgain() {
    app("Jobs")
    waitFor("Example Maps")
    rule.onNodeWithContentDescription("Search").performClick()
    rule.onNode(hasSetTextAction()).performTextInput("maps")
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText("A job on example.com")).fetchSemanticsNodes().isEmpty() }
    rule.onNodeWithText("Example Maps").assertExists()
    rule.onNodeWithContentDescription("Leave the search").performClick()
    waitFor("A job on example.com")
  }

  /** The dialogs that ask for a reason aren't opened here: a text field in any Material dialog never comes to rest under Robolectric. */
  @Test fun theActionsOfASelectionTakeThePlaceOfTheTabsAndCanBeUndone() {
    app("Jobs")
    waitFor("Example Maps")
    rule.onNodeWithText("Example Maps").performTouchInput { longClick() }
    listOf("All", "Skip", "Bring back", "More").forEach { rule.onNodeWithText(it).assertExists() }
    rule.onNodeWithText("Control").assertDoesNotExist()
    click("More")
    waitFor("Change status")
    click("Close")
    waitFor("Closed: 1 job")
    rule.onNodeWithText("Control").assertExists()
    assertEquals("closed", server.jobs.getValue("j1").status)
    server.jobs["j1"] = MAPS
    click("Undo")
    waitFor("Undone")
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText("Kotlin developer for the maps team") and hasText("Found")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test fun anActionLeavesAloneTheJobsItIsNotFor() {
    server.jobs["j1"] = MAPS.copy(status = SKIPPED)
    app("Jobs")
    waitFor("A job on example.com")
    rule.onNodeWithText("A job on example.com").performTouchInput { longClick() }
    click("Bring back")
    waitFor("Only skipped, rejected and closed jobs can be brought back.")
    assertEquals("found", server.jobs.getValue("j3").status)
  }

  @Test fun moreCloses() {
    app("Jobs")
    waitFor("Example Maps")
    rule.onNodeWithText("Example Maps").performTouchInput { longClick() }
    click("More")
    waitFor("Change status")
    click("Close")
    waitFor("Closed: 1 job")
    assertEquals("closed", server.jobs.getValue("j1").status)
  }

  @Test fun aJobsPageHoldsTheWholeBrief() {
    val opened = mutableListOf<Any>()
    show { JobScreen("j1", { opened += it }, onBack = {}) }
    waitFor("Example Maps")
    listOf(
      "An agent judges it next.", "Kotlin is the main language", "You write Kotlin.", "Maps for hikers", "Only one person could be found", "Robin Example", "You both made a map",
      "I walk a lot.", "Found by Morning searcher", "Found Kotlin developer for the maps team, Example Maps",
    ).forEach { scrollTo(it) }
    rule.onNodeWithText("Skip").assertExists()
    rule.onNodeWithText("Approve").assertDoesNotExist()
  }

  @Test fun theResumeIsATabOfItsOwn() {
    val opened = mutableListOf<Any>()
    show { JobScreen("j1", { opened += it }, onBack = {}) }
    waitFor("Example Maps")
    click("Resume")
    listOf("jh-desk@example.org", "https://alex.example.org/jh-desk", "Open the PDF", "I make maps people use.", "Made checkout survive traffic peaks").forEach { scrollTo(it) }
    rule.onNodeWithText("They answer slowly").assertDoesNotExist()
  }

  @Test fun aJobWithoutAResumeSaysSo() {
    show { JobScreen("j2", {}, onBack = {}) }
    waitFor("Example Bank")
    click("Resume")
    waitFor("No resume was made here")
  }

  @Test fun aReadyJobIsMarkedSubmittedAndAnUnknownOneIsFilledIn() {
    server.jobs["j1"] = MAPS.copy(status = READY)
    val opened = mutableListOf<Any>()
    var id by mutableStateOf("j1")
    show { key(id) { JobScreen(id, { opened += it }, onBack = {}) } }
    waitFor("I submitted it")
    click("I submitted it")
    waitFor("Did you send the application?")
    assertEquals("nothing is sent before the owner confirms", READY, server.jobs.getValue("j1").status)
    click("Yes, I sent it")
    rule.waitUntil(PATIENCE) { server.jobs.getValue("j1").status == "submitted" }
    id = "j3"
    waitFor("Fill in the details")
    click("Fill in the details")
    assertEquals(listOf<Any>(EditJob("j3")), opened)
  }

  @Test fun cocoIsToldSomethingAndAnswers() {
    server.cocoSays = "It is being written anew."
    val opened = mutableListOf<Any>()
    show { JobScreen("j1", { opened += it }, onBack = {}) }
    waitFor("Example Maps")
    click("Talk to Coco")
    scrollTo("They answer slowly")
    rule.onNode(hasSetTextAction()).performTextInput("Put my photo on it")
    rule.onNodeWithContentDescription("Send").performClick()
    waitFor("It is being written anew.")
    rule.onNode(hasSetTextAction()).assert(hasText("Put my photo on it", substring = true).not())
    click("Put my photo on it")
    assertEquals(EditNote("j1", server.jobs.getValue("j1").notes[1].id), opened.single())
  }

  @Test fun whatDidNotArriveCanBeSentAgainAndIsSaidOnce() {
    show { JobScreen("j1", {}, onBack = {}) }
    waitFor("Example Maps")
    click("Talk to Coco")
    rule.onNode(hasSetTextAction()).performTextInput("Shorter please")
    server.loseNextAnswer = true
    rule.onNodeWithContentDescription("Send").performClick()
    waitFor("Not sent")
    rule.onNodeWithContentDescription("Send").performClick()
    rule.waitUntil(PATIENCE) { rule.onAllNodesWithText("Sending").fetchSemanticsNodes().isEmpty() }
    assertEquals(1, server.jobs.getValue("j1").notes.count { it.text == "Shorter please" })
  }

  @Test fun aMessageIsDeleted() {
    var left = false
    show { NoteScreen("j1", "n1") { left = true } }
    waitFor("Delete this message")
    rule.onNodeWithText("Delete this message").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { left }
    assertEquals(emptyList<Any>(), server.jobs.getValue("j1").notes)
  }

  /** Shared before signing in: the draft is there when the app behind the sign-in opens. */
  @Test fun aSharedLinkWaitsAndIsAddedOnceConfirmed() {
    newJob.start("Look: https://example.net/jobs/5")
    show { MainNavigation(toToday = toToday) }
    waitFor("The address that is added")
    rule.onNodeWithText("https://example.net/jobs/5").assertExists()
    assertEquals("nothing is sent before the owner confirms", 3, server.jobs.size)
    rule.onNodeWithText("Add the job").performScrollTo().performClick()
    waitFor("Added. An agent judges it next")
    waitFor("A job on example.net")
    assertEquals("https://example.net/jobs/5", server.jobs.values.last().url)
    assertNull(newJob.state.value)
  }

  @Test fun aJobThatWasThereIsOpenedInstead() {
    newJob.start(MAPS.url!!)
    show { MainNavigation(toToday = toToday) }
    waitFor("Add the job")
    rule.onNodeWithText("Add the job").performScrollTo().performClick()
    waitFor("This job was here already")
    waitFor("Example Maps")
    assertEquals(3, server.jobs.size)
  }

  @Test fun correctingTheFactsSendsOnlyThose() {
    var left = false
    show { JobFormScreen("j1") { left = true } }
    waitFor("Company")
    rule.onNodeWithText("Language").performScrollTo().performTextInput("Good ")
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { left }
    assertTrue(server.sent, server.sent.startsWith("""{"language":"""))
  }

  @Test fun theHistoryIsNarrowedOpenedAndUndone() {
    app("Control")
    waitFor("Skipped Dull job")
    click("Activity")
    waitFor("Emails")
    rule.onNodeWithText("Runs").assertExists()
    click("Found")
    rule.waitUntil(PATIENCE) { rule.onAllNodes(hasText("Skipped Dull job")).fetchSemanticsNodes().isEmpty() }
    click("All")
    waitFor("Skipped Dull job")
    click("Skipped Dull job")
    waitFor("Before")
    rule.onNodeWithText("Found").assertExists()
    // Only once the undo arrives: the screen may still be loading the row.
    server.onChange = { server.history = server.history.map { if (it.id == 8L) it.copy(canUndo = false, undoneAt = 1_766_400_000_000) else it } }
    click("Undo this")
    rule.waitUntil(PATIENCE) { server.undone.isNotEmpty() && rule.onAllNodes(hasText("Undo this") or hasText("Undoing…")).fetchSemanticsNodes().isEmpty() }
    assertEquals(listOf(8L), server.undone)
  }

  @Test fun aRunShowsWhatWasSkippedAndWhy() {
    show { RunScreen("r1", {}, {}) }
    waitFor("Morning search")
    listOf("The board was slow", "No Kotlin", "Found Kotlin developer for the maps team, Example Maps").forEach { scrollTo(it) }
  }

  /** The history stands above it and moves it down when it arrives. */
  private fun openSearch() {
    waitFor("Skipped Dull job")
    waitFor("Remote IT jobs anywhere in the world")
    rule.waitForIdle()
    click("Search")
  }

  @Test fun aListForEverySearchIsEditedRowByRow() {
    app("Control")
    openSearch()
    waitFor("More options")
    click("More options")
    waitFor("Companies to watch")
    click("Companies to watch")
    waitFor("Add another")
    click("Add another")
    rule.waitForIdle()
    rule.onAllNodes(hasSetTextAction())[1].performTextInput("Example Bank")
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { server.search.companies == listOf("Example Maps", "Example Bank") }
  }

  @Test fun aSearchIsAddedStepByStep() {
    app("Control")
    openSearch()
    waitFor("Add a search")
    click("Add a search")
    waitFor("What kind of work?")
    click("IT")
    rule.onNode(hasSetTextAction()).performTextInput("Maps")
    click("Next")
    waitFor("Where?")
    // Typing leaves only what matches, above the field.
    rule.onNode(hasSetTextAction()).performTextInput("arm")
    waitFor("Armenia")
    rule.onNodeWithText("Netherlands").assertDoesNotExist()
    click("Armenia")
    waitFor("Netherlands")
    click("Armenia")
    click("Germany")
    click("Next")
    waitFor("What must it have?")
    scrollClick("Germany: €48,108.60 a year")
    scrollClick("The employer has to sponsor a visa")
    click("Next")
    waitFor("IT or Maps jobs in Germany")
    listOf("At least €48,108.60 a year", "The employer sponsors a visa").forEach { rule.onNode(hasText(it, substring = true)).assertExists() }
    // One answer is changed from the end, and leads back there.
    scrollClick("In Germany")
    waitFor("In which countries?")
    click("Germany")
    click("Done")
    waitFor("IT or Maps jobs anywhere in the world")
    rule.onNodeWithText("Title (optional)").performScrollTo().performTextInput("Dream job ")
    click("Add this search")
    waitFor("Search added")
    waitFor("Dream job")
    rule.onNodeWithText("IT or Maps jobs anywhere in the world").assertExists()
    val made = server.search.searches.last()
    assertEquals(SavedSearch(made.id, "Dream job", listOf("IT", "Maps"), pay = Pay(48_108.6, "EUR", "year"), sponsor = true), made)
  }

  @Test fun aSearchIsSwitchedOffAndDeleted() {
    show { MainNavigation(toToday = toToday) }
    click("Control")
    openSearch()
    waitFor("Add a search")
    rule.onNodeWithContentDescription("Remote IT jobs anywhere in the world").performClick()
    rule.waitUntil(PATIENCE) { !server.search.searches.single().enabled }
    click("Remote IT jobs anywhere in the world")
    waitFor("Is this right?")
    scrollClick("Delete this search")
    waitFor("Search deleted")
    waitFor("No searches yet")
    rule.onNodeWithText("Add a search").assertExists()
    rule.onNodeWithText("More options").assertDoesNotExist()
    assertEquals(emptyList<SavedSearch>(), server.search.searches)
  }

  private fun scrollClick(text: String) = rule.onNode(hasText(text, substring = true) and hasClickAction()).performScrollTo().performClick()

  @Test fun anAgentsKeyIsShownOnceAndLeavingWithoutItAsks() {
    app("Control")
    // Each part comes by itself and moves what is below it.
    listOf("Skipped Dull job", "Remote IT jobs anywhere in the world", "Morning searcher").forEach(::waitFor)
    click("Agents")
    waitFor("At work")
    click("Add")
    rule.onNodeWithText("Name").performTextInput("Writer")
    rule.onNodeWithText("Manage").performScrollTo().performClick()
    rule.onNodeWithText("Find jobs").performScrollTo().assertIsNotEnabled()
    rule.onNodeWithText("Make the agent").performScrollTo().performClick()
    waitFor("Copy the message")
    rule.onNodeWithText("Done").performScrollTo().performClick()
    waitFor("Leave without the key?")
    click("Stay")
    val copied = { context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text }
    rule.onNodeWithText("Copy only the key").performScrollTo().performClick()
    assertEquals("ck_made_up_key", copied())
    rule.onNodeWithText("Copy the MCP setup").performScrollTo().performClick()
    assertEquals("Made-up MCP setup, key ck_made_up_key", copied())
    rule.onNodeWithText("Copy the message").performScrollTo().performClick()
    assertEquals("Made-up briefing for Writer, key ck_made_up_key", copied())
    rule.onNodeWithText("Done").performScrollTo().performClick()
    waitFor("At work")
    rule.onNode(hasText("ck_made_up_key")).assertDoesNotExist()
    assertEquals(listOf("manage"), server.agents.last().rights)
  }

  @Test fun theWayToConnectThroughMcpCanBeCopied() {
    show { ConnectScreen {} }
    waitFor("2. Approve it")
    val copied = { context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text }
    rule.onNodeWithText("Copy the address").performScrollTo().performClick()
    assertEquals("https://jobs.example.com/mcp", copied())
    rule.onNodeWithText("Copy the command").performScrollTo().performClick()
    assertEquals("claude mcp add made-up", copied())
  }

  @Test fun theWebsiteIsToldAndSaysWhenItWasnt() {
    show { WebsiteHookScreen {} }
    waitFor("Where to send it")
    rule.onNodeWithText("The secret").assertDoesNotExist()
    rule.onNodeWithText("Where to send it").performTextInput("https://site.example.com/hook")
    rule.onNodeWithText("Save the address").performScrollTo().performClick()
    waitFor("Not sent yet")
    assertEquals("https://site.example.com/hook", server.hook.url)
    server.hookProblem = "The website answered 500"
    rule.onNodeWithText("Send now").performScrollTo().performClick()
    waitFor("Not sent: The website answered 500")
    server.hookProblem = ""
    rule.onNodeWithText("Send now").performScrollTo().performClick()
    waitFor("The website is up to date")
    rule.onNodeWithText("Copy the secret").performScrollTo().performClick()
    assertEquals("made-up-secret", context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
  }

  @Test fun revokingAnAgentAsksFirst() {
    show { AgentScreen("a1", {}, {}) }
    waitFor("Revoke Morning searcher")
    rule.onNodeWithText("Revoke Morning searcher").performScrollTo().performClick()
    assertNull(server.agents.single().revokedAt)
    click("Revoke")
    rule.waitUntil(PATIENCE) { server.agents.single().revokedAt != null }
  }

  @Test fun theGuideIsReadAsAnAgentReadsIt() {
    show { GuideScreen(null) {} }
    waitFor("guide for an agent with every right")
    click("As it is read by")
    click("Morning searcher")
    waitFor("guide for Morning searcher")
  }
}
