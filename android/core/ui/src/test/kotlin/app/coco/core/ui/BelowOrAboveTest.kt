package app.coco.core.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class BelowOrAboveTest {
  private fun place(field: IntRect, list: Int) = BelowOrAbove.calculatePosition(field, IntSize(400, 500), LayoutDirection.Ltr, IntSize(300, list))

  @Test fun theListIsBelowUnlessTheKeyboardIsThere() {
    assertEquals(IntOffset(20, 160), place(IntRect(20, 100, 320, 160), 200))
    assertEquals("no room below", IntOffset(20, 200), place(IntRect(20, 400, 320, 460), 200))
    assertEquals("no room anywhere", IntOffset(20, 160), place(IntRect(20, 100, 320, 160), 450))
  }
}
