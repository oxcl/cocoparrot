package app.coco.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTest {
  @Test fun highlighted_boldsEachMatch_andSkipsRangesOutsideTheText() {
    val text = "pay 123456 now"
    val s = highlighted(text, listOf(4..9, 12..40, -1..2), Color.Red, Color.Yellow)
    assertEquals(text, s.text)
    assertEquals(1, s.spanStyles.size)
    val span = s.spanStyles.single()
    assertEquals(4, span.start)
    assertEquals(10, span.end)
    assertEquals(FontWeight.Bold, span.item.fontWeight)
    assertEquals(Color.Red, span.item.color)
    assertEquals(Color.Yellow, span.item.background)
  }

  @Test fun snippetAround_keepsShortOrEarlyMatchesAsTheyAre() {
    val ranges = listOf(10..12)
    val body = "x".repeat(200)
    val (text, shifted) = snippetAround(body, ranges)
    assertSame(body, text)
    assertEquals(ranges, shifted)
    val none = snippetAround(body, emptyList())
    assertSame(body, none.first)
    assertTrue(none.second.isEmpty())
  }

  @Test fun snippetAround_startsAtAWordShortlyBeforeALateMatch_andShiftsTheRanges() {
    val body = "word ".repeat(30) + "MATCH and the rest"
    val at = body.indexOf("MATCH")
    val (text, ranges) = snippetAround(body, listOf(at..at + 4, 3..5))
    assertTrue(text.startsWith("…"))
    assertTrue("starts on a word boundary: $text", text.startsWith("…word "))
    // The range before the cut is dropped; the match still points at "MATCH".
    assertEquals(1, ranges.size)
    assertEquals("MATCH", text.substring(ranges[0].first, ranges[0].last + 1))
    assertTrue(ranges[0].first < 40)
  }

  @Test fun neitherTheCutNorAMarkSplitsAnEmoji() {
    val body = "\uD83D\uDE00".repeat(40) + " flight"
    val (text, ranges) = snippetAround(body, listOf(81..86))
    assertTrue(text.startsWith("…\uD83D\uDE00"))
    assertEquals("flight", text.substring(ranges[0].first, ranges[0].last + 1))

    val span = highlighted("ab \uD83D\uDE00 cd", listOf(4..5), Color.Red, Color.Yellow).spanStyles.single()
    assertEquals(3 to 6, span.start to span.end)
    val first = highlighted("ab \uD83D\uDE00 cd", listOf(2..3), Color.Red, Color.Yellow).spanStyles.single()
    assertEquals(2 to 5, first.start to first.end)
  }
}
