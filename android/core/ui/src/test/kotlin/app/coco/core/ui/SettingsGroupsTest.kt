package app.coco.core.ui

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsGroupsTest {
  @get:Rule val rule = createComposeRule()

  private val groups = listOf(
    SettingsGroup("look", "Look", "Theme", Icons.Outlined.Search, listOf(
      Setting("Preview", found = false) { Text("A preview") },
      Setting("Theme", "dark night") { Text("Choose a theme") },
      Setting("Text size", "font") { Text("Choose a size") },
    )),
    SettingsGroup("privacy", "Privacy", "Lock", Icons.Outlined.Search, listOf(Setting("App lock", "fingerprint") { Text("Lock it") })),
  )

  private fun find(query: String) = findSettings(groups, query).map { (g, s) -> g.id to s.map { it.title } }

  @Test fun aSettingIsFoundByItsNameItsOtherWordsOrItsGroup() {
    assertEquals(listOf("look" to listOf("Theme")), find("DARK"))
    assertEquals(listOf("look" to listOf("Text size")), find("size te"))
    assertEquals(listOf("privacy" to listOf("App lock")), find("finger"))
    assertEquals(listOf("look" to listOf("Theme", "Text size")), find("look")) // not the preview
    assertEquals(emptyList<Any>(), find("dark finger"))
    assertEquals(emptyList<Any>(), find(" "))
  }

  @Test fun aGroupOpensItsPage() {
    rule.setContent { CocoTheme(CocoBrand("App", Icons.Outlined.Search, Accents.Red)) { GroupedSettings(groups, onBack = {}) } }
    rule.onNodeWithText("Look").performClick()
    rule.onNodeWithText("Choose a theme").assertIsDisplayed()
    rule.onNodeWithText("A preview").assertIsDisplayed()
  }

  @Test fun theSearchShowsTheSettingItself() {
    rule.setContent { CocoTheme(CocoBrand("App", Icons.Outlined.Search, Accents.Red)) { GroupedSettings(groups, onBack = {}) } }
    rule.onNode(hasSetTextAction()).performTextInput("night")
    rule.onNodeWithText("Choose a theme").assertIsDisplayed()
    rule.onNodeWithText("Privacy").assertDoesNotExist()
  }
}
