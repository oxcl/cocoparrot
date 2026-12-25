package app.coco.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import app.coco.assistant.chat.Block
import app.coco.assistant.chat.blocks
import app.coco.assistant.chat.inline
import app.coco.assistant.chat.rightToLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
  @Test fun `an answer is taken apart`() {
    val text = """
      |## Cake ##
      |You need:
      |more than hope.
      |
      |- eggs
      |  (three)
      |  - brown ones
      |2. flour
      |
      |> Bake it.
      |> Slowly.
      |---
      |```kotlin
      |val a = "**b**"
      |
      |# no heading
      |```
      |Done
    """.trimMargin()
    assertEquals(
      listOf(
        Block.Heading("Cake"),
        Block.Paragraph("You need:\nmore than hope."),
        Block.Item("•", "eggs\n(three)", 0),
        Block.Item("•", "brown ones", 1),
        Block.Item("2.", "flour", 0),
        Block.Quote("Bake it.\nSlowly."),
        Block.Line,
        Block.Code("val a = \"**b**\"\n\n# no heading"),
        Block.Paragraph("Done"),
      ),
      blocks(text),
    )
  }

  @Test fun `code that is still being written is code`() = assertEquals(listOf(Block.Code("a\nb")), blocks("```\na\nb"))

  @Test fun `marks are shown as what they mean`() {
    val text = inline("A **bold *and* `co*de`** _word_, snake_case_name, 2 * 3 * 4, [Coco](https://coco.test/a_b) and [no](javascript:x) **open", Color.Red, Color.Gray)
    assertEquals("A bold and co*de word, snake_case_name, 2 * 3 * 4, Coco and [no](javascript:x) **open", text.text)
    fun styled(find: (androidx.compose.ui.text.SpanStyle) -> Boolean) = text.spanStyles.filter { find(it.item) }.map { text.text.substring(it.start, it.end) }
    assertEquals(listOf("bold and co*de"), styled { it.fontWeight == FontWeight.Bold })
    assertEquals(listOf("and", "word"), styled { it.fontStyle == FontStyle.Italic })
    assertEquals(listOf("https://coco.test/a_b"), text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Url).url })
  }

  @Test fun `the first letter gives the direction`() {
    assertTrue(rightToLeft("1. **سلام** Coco"))
    assertFalse(rightToLeft("Coco سلام"))
    assertFalse(rightToLeft("123"))
  }
}
