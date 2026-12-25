package app.coco.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTextTest {
  private fun bold(start: Int, end: Int) = Mark("bold", start, end)

  @Test fun aStyleIsPutOnMergedAndTakenOff() {
    val r = Rich("Hello dear friend").styled("bold", 0, 5, true).styled("bold", 5, 10, true)
    assertEquals(listOf(bold(0, 10)), r.marks)
    assertTrue(r.has("bold", 2, 10))
    assertFalse(r.has("bold", 2, 11))
    assertEquals(listOf(bold(0, 2), bold(4, 10)), r.styled("bold", 2, 4, false).marks)
  }

  @Test fun whatIsTypedMovesTheFormattingAlong() {
    val r = Rich("ab cd", listOf(bold(0, 2), Mark("link", 3, 5, href = "https://x.test")))
    // At the end of the bold word, on in bold; a link doesn't grow at its ends, only inside.
    assertEquals(Rich("abX cd", listOf(bold(0, 3), Mark("link", 4, 6, href = "https://x.test"))), r.replaced(2, 0, "X", setOf("bold")))
    assertEquals(listOf(bold(0, 2), Mark("link", 4, 6, href = "https://x.test")), r.replaced(2, 0, "X", emptySet()).marks)
    assertEquals(5, r.replaced(5, 0, "X", emptySet()).marks.last().end)
    assertEquals(6, r.replaced(4, 0, "X", emptySet()).marks.last().end)
    // The keyboard corrects a whole word.
    assertEquals(Rich("xyz cd", listOf(bold(0, 3), Mark("link", 4, 6, href = "https://x.test"))), r.replaced(0, 2, "xyz", setOf("bold")))
    assertEquals(Rich("a", listOf(bold(0, 1))), r.replaced(1, 4, "", emptySet()))
    assertEquals(emptyList<Mark>(), r.replaced(0, 5, "", emptySet()).marks)
  }

  @Test fun anImageIsOneCharacterAndGoesWithIt() {
    val r = Rich("ab").withImage(1, 0, "pic", 40)
    assertEquals(Rich("a${IMAGE}b", listOf(Mark("image", 1, 2, file = "pic", width = 40))), r)
    assertEquals(Rich("a${IMAGE}Xb", r.marks), r.replaced(2, 0, "X", emptySet()))
    assertEquals(Rich("ab"), r.replaced(1, 1, "", emptySet()))
  }

  @Test fun aLinkIsAddedChangedAndRemoved() {
    val r = Rich("see here", listOf(bold(0, 8))).linked(4, 8, "here", "https://a.test")
    assertEquals(Mark("link", 4, 8, href = "https://a.test"), r.linkAt(5, 5))
    val changed = r.linked(4, 8, "this page", "https://b.test")
    assertEquals(Rich("see this page", listOf(bold(0, 13), Mark("link", 4, 13, href = "https://b.test"))), changed)
    assertEquals(Rich("see this page", listOf(bold(0, 13))), changed.linked(4, 13, "this page", null))
    assertEquals(Rich("a x", listOf(Mark("link", 2, 3, href = "https://x.test"))), Rich("a ").linked(2, 2, "x", "https://x.test"))
  }

  @Test fun linesBecomeAListAndLinesAgain() {
    val plain = Rich("a\nb\nc", listOf(bold(2, 3)))
    val (bullets, end) = plain.listed(0, 3, numbered = false)
    assertEquals(Rich("• a\n• b\nc", listOf(bold(6, 7))) to 7, bullets to end)
    val (numbers, end2) = bullets.listed(0, end, numbered = true)
    assertEquals(Rich("1. a\n2. b\nc", listOf(bold(8, 9))) to 9, numbers to end2)
    assertEquals(plain to 3, numbers.listed(0, end2, numbered = true))
    assertEquals(Rich("• ") to 2, Rich("").listed(0, 0, numbered = false))
    assertEquals(Rich("a\n• ") to 4, Rich("a\n").listed(2, 2, numbered = false))
  }

  @Test fun enterGoesOnWithAListAndEndsItOnAnEmptyItem() {
    assertEquals(Rich("• a\n• ") to 6, Rich("• a\n").continued(4))
    assertEquals(Rich("9. a\n10. ") to 9, Rich("9. a\n").continued(5))
    assertEquals(Rich("• a\n") to 4, Rich("• a\n• \n").continued(7))
    assertEquals(Rich("• a\n• b") to 6, Rich("• a\nb").continued(4))
    assertNull(Rich("a\n").continued(2))
    assertNull(Rich("\n").continued(1))
  }

  @Test fun aTypedLinkIsCompletedAndOneThatCouldRunIsNotTaken() {
    assertEquals(
      listOf("https://example.com/a", "http://x.test", "mailto:me@x.test", "tel:+1", null, null, null, null),
      listOf("example.com/a", "http://x.test", "me@x.test", "tel:+1", "localhost", "javascript:alert(1)", "a b.test", "").map(::linkOf),
    )
  }
}
