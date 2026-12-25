package app.coco.calendar.ui

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.coco.calendar.CalendarBrand
import app.coco.calendar.at
import app.coco.calendar.core.Occurrence
import app.coco.calendar.event
import app.coco.calendar.own
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A block of the hour grid shows whole lines only, at a large font too. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class EventBlockTest {
  @get:Rule val rule = createComposeRule()

  private class Line(val text: String, val bottom: Float, val room: Float, val ellipsized: Boolean)

  private fun block(title: String, width: Int, height: Int): List<Line> {
    val e = event("e", "2026-12-24T10:00", "2026-12-24T10:30").copy(title = title, location = "Kitchen")
    val o = Occurrence(e, null, own, e.start, at(e.start), at(e.end), 0, 0)
    var limit = 0f
    rule.setContent {
      val d = Density(LocalDensity.current.density, 1.3f)
      limit = with(d) { height.dp.toPx() }
      CompositionLocalProvider(LocalDensity provides d) { CocoTheme(CalendarBrand) { EventBlock(o, "Europe/Berlin", Modifier.size(width.dp, height.dp)) {} } }
    }
    val nodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
    return nodes.map { node ->
      val results = mutableListOf<TextLayoutResult>()
      node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
      val r = results.single()
      val last = r.lineCount - 1
      Line(
        node.config[SemanticsProperties.Text].joinToString(), node.positionInRoot.y + r.getLineBottom(last),
        minOf(limit, node.positionInRoot.y + r.size.height), r.isLineEllipsized(last),
      )
    }
  }

  private fun whole(lines: List<Line>) {
    assertTrue("nothing shown", lines.isNotEmpty())
    for (l in lines) assertTrue("cut through: ${l.text} ends at ${l.bottom}, room to ${l.room}", l.bottom <= l.room + 1f)
  }

  private fun missingIsMarked(lines: List<Line>) = assertTrue("no ellipsis", lines.any { it.ellipsized || it.text.endsWith("…") })

  @Test fun aLongTitleInAShortBlock() {
    val lines = block("Water the plants on the balcony before leaving", 90, 36)
    whole(lines)
    missingIsMarked(lines)
  }

  @Test fun aNarrowBlockWithOneWordToALine() {
    val lines = block("Congratulations everybody tremendously", 30, 36)
    whole(lines)
    missingIsMarked(lines)
  }

  @Test fun aNarrowBlockWithShortWords() {
    val lines = block("Collect the laundry from the launderette", 36, 36)
    whole(lines)
    missingIsMarked(lines)
  }

  @Test fun aTallBlockShowsEverything() {
    val lines = block("Lunch", 200, 120)
    whole(lines)
    assertTrue(lines.size == 3 && lines.none { it.ellipsized })
  }
}
