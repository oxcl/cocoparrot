package app.coco.messenger

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
  @Test fun aPageClosesOnce_andNeverTheOneBelow() {
    val pages = mutableListOf("inbox", "settings", "account")
    repeat(2) { pages.close("account") } // a double tap on its back arrow
    assertEquals(listOf("inbox", "settings"), pages)
    repeat(2) { pages.close("settings") }
    pages.close("inbox")
    assertEquals(listOf("inbox"), pages)
  }
}
