package app.coco.jobs.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.coco.jobs.EditResumeEntry
import app.coco.jobs.MainNavigation
import app.coco.jobs.data.Bullet
import app.coco.jobs.data.ChosenEntry
import app.coco.jobs.data.ChosenSkills
import app.coco.jobs.data.EntryData
import app.coco.jobs.data.Entry
import app.coco.jobs.data.JOB
import app.coco.jobs.data.SHOP
import app.coco.jobs.data.Skill
import app.coco.jobs.data.SkillGroup
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The resumes: what each picks from the profile. */
class ResumeScreensTest : ScreenTest() {
  private val general get() = server.resumes.first { it.id == "r1" }

  private fun with(change: () -> Unit) {
    change()
    runBlocking { repo.refresh() }
  }

  @Test fun aNewResumeIsAddedFromTheProfileAndOpens() {
    show { MainNavigation(toToday = toToday) }
    rule.onNodeWithText("Profile").performClick()
    scrollTo("The main page of your website")
    // Every section has its own "Add": the one on the line of this heading.
    val line = rule.onNodeWithText("Resumes").fetchSemanticsNode().boundsInRoot
    val add = rule.onAllNodesWithText("Add")
    add[add.fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.center.y in line.top..line.bottom }].performClick()
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.onNodeWithText("Enter what you call it").assertExists()
    rule.onNodeWithText("What you call it").performScrollTo().performTextInput("Backend")
    rule.onNodeWithText("Title").performScrollTo().performTextInput("Backend Developer")
    rule.onNodeWithText("Save").performScrollTo().performClick()
    waitFor("Not on it")
    assertEquals("Backend Developer", server.resumes.last().headline)
    assertTrue("languages" in server.resumes.last().sections)
  }

  @Test fun anEntryIsPutOnItWithItsLinesInOrder() {
    server.details["e1"] = SHOP.copy(bullets = listOf(Bullet("one", "e1", "First **line**{hl}"), Bullet("two", "e1", "Second line"), Bullet("ai", "e1", "Drafted", author = "ai")))
    runBlocking { repo.refreshEntry("e1") }
    show { ResumeEntryScreen("r1", "e1") {} }
    waitFor("First line")
    rule.onNodeWithText("Drafted").assertDoesNotExist()
    rule.onNodeWithText("First line").performScrollTo().performClick()
    rule.onNodeWithText("Second line").performScrollTo().performClick()
    rule.onNodeWithContentDescription("Move Second line up").performScrollTo().performClick()
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { general.entries.isNotEmpty() }
    assertEquals(listOf(ChosenEntry("e1", bullets = listOf("two", "one"))), general.entries)
  }

  @Test fun whatIsOnItCanBeMovedUp() {
    with {
      server.details["e2"] = Entry("e2", JOB, data = EntryData(organization = "Other place", title = "Gardener"))
      server.resumes = listOf(general.copy(entries = listOf(ChosenEntry("e1"), ChosenEntry("gone"), ChosenEntry("e2", "Head gardener"))))
    }
    val opened = mutableListOf<NavKey>()
    show { ResumeScreen("r1", { opened += it }) {} }
    scrollTo("Head gardener")
    rule.onNodeWithText("Head gardener").performClick()
    assertEquals(EditResumeEntry("r1", "e2"), opened.single())
    rule.onNode(theList).performScrollToNode(hasContentDescription("Move Gardener up"))
    rule.onNodeWithContentDescription("Move Gardener up").performClick()
    rule.waitUntil(PATIENCE) { general.entries.first().id == "e2" }
    waitFor("Moved up")
  }

  @Test fun skillsAreWrittenOnceAndPickedPerResume() {
    show { SkillsScreen(null) {} }
    rule.onNodeWithText("What the group is called").performTextInput("Tools")
    rule.onNodeWithText("Skills").performTextInput("Git | git\nBash")
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { server.profile.basics.skillGroups.isNotEmpty() }
    assertEquals(listOf("Git" to "git", "Bash" to null), server.profile.basics.skillGroups.single().items.map { it.name to it.icon })
  }

  @Test fun pickedSkillsAreSaved() {
    with { server.profile = server.profile.copy(basics = server.profile.basics.copy(skillGroups = listOf(SkillGroup("g1", "Tools", listOf(Skill("s1", "Git"), Skill("s2", "Bash")))))) }
    show { ResumeSkillsScreen("r1") {} }
    rule.onNodeWithText("Bash").performClick()
    rule.onNodeWithText("Another name for it on this resume").performScrollTo().performTextInput("OS")
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { general.skillGroups.isNotEmpty() }
    assertEquals(listOf(ChosenSkills("g1", "OS", listOf("s2"))), general.skillGroups)
  }
}
