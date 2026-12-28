package app.coco.jobs.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.navigation3.runtime.NavKey
import app.coco.jobs.EditMaterial
import app.coco.jobs.MainNavigation
import app.coco.jobs.OpenEntry
import app.coco.jobs.data.SHOP
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Profile tab and everything it leads to. */
@OptIn(ExperimentalTestApi::class)
class ProfileScreensTest : ScreenTest() {
  @Test fun theProfileTabShowsEverything() {
    val opened = mutableListOf<NavKey>()
    var tab by mutableIntStateOf(TODAY)
    show { HomeScreen(tab, { tab = it }, {}) { opened += it } }
    rule.onNodeWithText("Profile").performClick()
    rule.onNodeWithText("Alex Example").assertExists()
    rule.onNodeWithText("German").assertExists()
    scrollTo("Backend developer")
    rule.onNodeWithText("Backend developer").performClick()
    scrollTo("Likes maps")
    rule.onNodeWithText("Likes maps").performClick()
    assertEquals(listOf<NavKey>(OpenEntry("e1"), EditMaterial(null, "g1")), opened)
  }

  @Test fun aLongPressSelectsAndDeleteCanBeUndone() {
    show { MainNavigation(toToday = toToday) }
    rule.onNodeWithText("Profile").performClick()
    scrollTo("Backend developer")
    rule.onNodeWithText("Backend developer").performTouchInput { longClick() }
    rule.onNodeWithText("1 selected").assertExists()
    rule.onNodeWithText("Control").assertDoesNotExist()
    rule.onNodeWithText("Delete").performClick()
    waitFor("Undo")
    assertTrue(repo.profile.value!!.entries.isEmpty())
    server.details["e1"] = SHOP
    rule.onNodeWithText("Undo").performClick()
    waitFor("Undone")
    assertEquals(listOf(1L), server.undone)
    assertEquals("e1", repo.profile.value!!.entries.single().id)
  }

  @Test fun anEntryShowsWhoAddedWhatAndThatItCanBeOnACv() {
    val opened = mutableListOf<NavKey>()
    show { EntryScreen("e1", { opened += it }, onBack = {}) }
    rule.onNodeWithText("April 2023 – now").assertExists()
    rule.onNodeWithText("Can be on my CV").assertIsOn()
    scrollTo("Added by Repo reader")
    rule.onNode(hasText("Repository: example/shop", substring = true)).assertExists()
    scrollTo("Written by you")
    scrollTo("Drafted by AI")
    scrollTo("Reference letter.pdf")
    rule.onNodeWithText("Write material").performClick()
    assertEquals(EditMaterial("e1"), opened.single())
  }

  @Test fun deletingFromAFormGoesBackAndOffersUndo() {
    show { MainNavigation(toToday = toToday) }
    rule.onNodeWithText("Profile").performClick()
    scrollTo("Likes maps")
    rule.onNodeWithText("Likes maps").performClick()
    rule.onNodeWithText("Delete this material").performScrollTo().performClick()
    waitFor("Undo")
    rule.onNodeWithText("Control").assertExists()
    assertTrue(repo.profile.value!!.general.isEmpty())
  }

  /** A form that went away with what it shows would take its own "go back and offer Undo" with it. */
  @Test fun aFormStaysWhenWhatItShowsIsGone() {
    var bullet by mutableStateOf(true)
    show { if (bullet) BulletScreen("e1", "b1") {} else MaterialScreen("e1", "m1") {} }
    runBlocking { repo.deleteBullet(SHOP.bullets.single()) }
    rule.waitForIdle()
    rule.onNodeWithText("Delete this bullet").assertExists()
    bullet = false
    rule.waitForIdle()
    runBlocking { repo.saveMaterial(SHOP.material.first(), null, "Moved") }
    rule.waitForIdle()
    rule.onNodeWithText("Delete this material").assertExists()
  }

  @Test fun selectedWordsOfABulletAreMarked() {
    show { BulletScreen("e1", "b1") {} }
    val was = SHOP.bullets.single().text
    val word = was.substringBefore(' ')
    rule.onNodeWithText("Highlight").performScrollTo().performClick()
    waitFor("Select the words in the text first.")
    rule.onNode(hasSetTextAction() and hasText(was)).performTextInputSelection(TextRange(0, word.length))
    rule.onNodeWithText("Highlight").performScrollTo().performClick()
    waitFor("**$word**{hl}" + was.substring(word.length))
  }

  @Test fun switchingAnEntryOffForCvsSavesIt() {
    show { EntryScreen("e1", {}, onBack = {}) }
    rule.onNodeWithText("Can be on my CV").performClick()
    rule.waitUntil(PATIENCE) { repo.entries.value["e1"]!!.onCv.not() }
    waitFor("Kept off your CVs")
  }

  @Test fun aNewProjectNeedsATitleAndCanStayOffCvs() {
    show { EntryFormScreen("project", null, onBack = {}, onAdded = {}) }
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.onNodeWithText("Enter the title").assertExists()
    rule.onNodeWithText("Title").performScrollTo().performTextInput("Bird map")
    rule.onNodeWithText("Can be on my CV").performScrollTo().performClick()
    rule.onNodeWithText("Save").performScrollTo().performClick()
    rule.waitUntil(PATIENCE) { repo.profile.value!!.entries.any { it.data.title == "Bird map" && !it.onCv } }
  }

  @Test fun aFormKeepsWhatWasTypedWhenTheScreenIsRebuilt() {
    val restoration = StateRestorationTester(rule)
    restoration.setContent { Screen { EntryFormScreen("job", null, onBack = {}, onAdded = {}) } }
    rule.onNodeWithText("Organization").performTextInput("Example Bakery")
    restoration.emulateSavedInstanceStateRestore()
    rule.onNodeWithText("Example Bakery").assertExists()
  }

  @Test fun everyOtherScreenOpens() {
    val screens = listOf<@Composable () -> Unit>(
      { BasicsScreen {} }, { IntroScreen(null) {} }, { MaterialScreen("e1", "m2") {} }, { MaterialScreen(null, null) {} },
      { BulletScreen("e1", "b1") {} }, { EntryFormScreen("job", "e1", {}, {}) }, { EntryFormScreen("education", null, {}, {}) },
      { EntryFormScreen("writing", null, {}, {}) },
    )
    var shown by mutableIntStateOf(0)
    show { key(shown) { screens[shown]() } }
    screens.indices.forEach {
      shown = it
      rule.waitForIdle()
      rule.onNodeWithText("Save").assertExists()
    }
  }
}
