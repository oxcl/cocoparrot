package app.coco.core.ui

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.coco.core.items.DateFilter
import app.coco.core.items.SearchFilters
import app.coco.core.search.AgentState
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared search views on a simulated Android. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SearchViewsTest {
  @get:Rule val rule = createComposeRule()

  private val brand = CocoBrand("Test", Icons.Outlined.Search, Accents.Green)

  private fun bar(filters: SearchFilters = SearchFilters()) = StateRestorationTester(rule).apply {
    setContent { CocoTheme(brand) { SearchFilterBar(filters, {}, contacts = { emptyList() }) } }
  }

  @Test fun theContactChooserAndWhatWasTypedSurviveARotation() {
    val screen = bar()
    rule.onNodeWithText("Contact").performClick()
    rule.onNodeWithText("Name, number or address").performTextInput("ann")
    screen.emulateSavedInstanceStateRestore()
    rule.onNodeWithText("Use “ann”").assertExists()
  }

  @Test fun theCustomRangeAndItsDaysSurviveARotation() {
    val range = DateFilter.Range(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 4))
    val screen = bar(SearchFilters(date = range))
    rule.onNodeWithText(dateLabel(range, LocalDate.now())).performClick()
    rule.onNodeWithText("Custom range…").performClick()
    rule.onNodeWithText("Custom range").assertExists()
    screen.emulateSavedInstanceStateRestore()
    rule.onNodeWithText("Custom range").assertExists()
    rule.onNodeWithText("OK").assertIsEnabled()
  }

  @Test fun aScreenReaderIsToldEachStepAndTheOutcome() {
    var state by mutableStateOf<AgentState>(AgentState.Running("Searching “flight”"))
    rule.setContent { CocoTheme(brand) { AgentResults(state, onStop = {}, onClose = {}, onRetry = {}) {} } }
    val live = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    live.assertContentDescriptionEquals("Searching with AI. Searching “flight”")
    state = AgentState.Done(emptyList())
    live.assertContentDescriptionEquals("The AI found no message that matches.")
    state = AgentState.Failed("Can't reach the server.")
    live.assertContentDescriptionEquals("Can't reach the server.")
  }
}
