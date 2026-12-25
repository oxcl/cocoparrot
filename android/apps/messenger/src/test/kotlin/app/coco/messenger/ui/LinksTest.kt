package app.coco.messenger.ui

import app.coco.messenger.ui.screens.linksIn
import org.junit.Assert.assertEquals
import org.junit.Test

class LinksTest {
  private fun check(text: String, vararg expected: Pair<String, String>) =
    assertEquals(text, expected.toList(), linksIn(text).map { text.substring(it.start, it.end) to it.uri })

  @Test fun findsLinksInAText() {
    check("Order: https://example.am/o?id=5&x=1.", "https://example.am/o?id=5&x=1" to "https://example.am/o?id=5&x=1")
    check("Տես www.example.am։", "www.example.am" to "https://www.example.am")
    check("(see http://example.com/a_(b))", "http://example.com/a_(b)" to "http://example.com/a_(b)")
    check("Pay at bit.ly/3xYz, or example.com!", "bit.ly/3xYz" to "https://bit.ly/3xYz", "example.com" to "https://example.com")
    check("Https://Example.com", "Https://Example.com" to "https://Example.com")
    check("write to info@example.com", "info@example.com" to "mailto:info@example.com")
  }

  @Test fun leavesOrdinaryTextAlone() {
    for (t in listOf("Ok.See you at 9.30", "Come at 9.am", "1/2 and and/or", "12.50.com2", "v1.2.3", "https://", "Hello...world")) check(t)
  }
}
