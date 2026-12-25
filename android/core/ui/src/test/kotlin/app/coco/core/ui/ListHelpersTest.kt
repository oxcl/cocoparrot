package app.coco.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListHelpersTest {
  @Test fun countLabel_capsAt99() {
    assertEquals("1", countLabel(1))
    assertEquals("99", countLabel(99))
    assertEquals("99+", countLabel(100))
    assertEquals("99+", countLabel(12_345))
  }

  @Test fun isNearEnd_triggersWithinFiveRowsOfTheEnd() {
    assertFalse(isNearEnd(lastVisibleIndex = 10, totalRows = 50))
    assertFalse(isNearEnd(lastVisibleIndex = 44, totalRows = 50))
    assertTrue(isNearEnd(lastVisibleIndex = 45, totalRows = 50))
    assertTrue(isNearEnd(lastVisibleIndex = 49, totalRows = 50))
    // A short list that fits on screen is always "near the end".
    assertTrue(isNearEnd(lastVisibleIndex = 0, totalRows = 3))
    assertTrue(isNearEnd(lastVisibleIndex = 20, totalRows = 30, ahead = 10))
  }
}
