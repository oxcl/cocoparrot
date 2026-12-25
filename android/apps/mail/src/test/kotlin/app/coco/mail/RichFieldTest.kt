package app.coco.mail

import android.app.Application
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.style.CharacterStyle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The text field and what is kept of it stay the same, however the keyboard changes the text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp")
class RichFieldTest {
  private var kept = Rich("")
  private fun editor(start: Rich): Pair<RichState, RichField> {
    kept = start
    val state = RichState(start) { kept = it }
    val field = RichField(ApplicationProvider.getApplicationContext(), state, { ColorDrawable(Color.RED) }) {}
    state.field = field
    field.look(Typeface.DEFAULT, Typeface.DEFAULT_BOLD, 16f, 23f, Color.BLACK, Color.GRAY, Color.BLUE, Color.CYAN)
    field.setSelection(field.length())
    return state to field
  }
  private fun RichField.type(s: String) { text.replace(selectionStart, selectionEnd, s) }
  private fun RichField.styled() = text.getSpans(0, length(), CharacterStyle::class.java).size

  @Test fun aStyleChosenAtTheCursorHoldsUntilItIsTurnedOff() {
    val (state, field) = editor(Rich("Hi "))
    state.toggle("bold")
    field.type("d")
    // Keyboards write the whole word again with each letter.
    field.text.replace(3, 4, "dear")
    state.toggle("bold")
    field.type(" you")
    assertEquals(Rich("Hi dear you", listOf(Mark("bold", 3, 7))), kept)
    assertEquals(kept.text, field.text.toString())
    assertEquals(1, field.styled())
  }

  @Test fun enterGoesOnWithAList() {
    val (state, field) = editor(Rich("one"))
    state.list(numbered = false)
    field.type("\n")
    field.type("two")
    assertEquals("• one\n• two", kept.text)
    field.type("\n")
    field.type("\n")
    assertEquals("• one\n• two\n", kept.text)
    assertEquals(kept.text, field.text.toString())
    assertEquals(field.length(), field.selectionStart)
  }

  @Test fun undoAndRedoTakeTheFormattingAlong() {
    val start = Rich("Hello", listOf(Mark("bold", 0, 5)))
    val (state, field) = editor(start)
    field.setSelection(0, 5)
    state.toggle("italic")
    field.text.delete(0, 5)
    assertEquals(Rich(""), kept)
    state.undo()
    assertEquals(setOf("bold", "italic"), kept.marks.map { it.type }.toSet())
    state.undo()
    assertEquals(start, kept)
    assertEquals("Hello", field.text.toString())
    assertFalse(state.canUndo)
    state.redo()
    state.redo()
    assertEquals(Rich(""), kept)
  }

  @Test fun anImageStandsOnItsOwnLineAndIsDeletedAsOne() {
    val (state, field) = editor(Rich("ab"))
    field.setSelection(1)
    state.image("pic", 40)
    assertEquals(Rich("a\n$IMAGE\nb", listOf(Mark("image", 2, 3, file = "pic", width = 40))), kept)
    assertEquals(4, field.selectionStart)
    field.text.delete(2, 3)
    assertEquals(Rich("a\n\nb"), kept)
    assertEquals(0, field.styled())
  }
}
