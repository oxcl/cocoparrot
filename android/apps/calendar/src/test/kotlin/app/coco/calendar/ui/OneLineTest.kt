package app.coco.calendar.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.coco.calendar.CalendarBrand
import app.coco.core.ui.CocoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A name that doesn't fit keeps its beginning, which is on the right in Persian. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "xhdpi")
class OneLineTest {
  @get:Rule val rule = createComposeRule()

  @Test fun theBeginningIsKept() {
    val latin = "Remembrance Day"
    val persian = "محمدحسین رضایی نژاد"
    rule.setContent { CocoTheme(CalendarBrand) { Column { for (name in listOf(latin, persian)) OneLine(AnnotatedString(name), LocalTextStyle.current, Modifier.width(40.dp)) } } }
    val left = rule.onNodeWithText(latin).getUnclippedBoundsInRoot()
    val right = rule.onNodeWithText(persian).getUnclippedBoundsInRoot()
    assertEquals(0f, left.left.value, 0.6f)
    assertTrue("cut on the right", left.right > 41.dp)
    assertEquals(40f, right.right.value, 0.6f)
    assertTrue("cut on the left", right.left < (-1).dp)
  }
}
