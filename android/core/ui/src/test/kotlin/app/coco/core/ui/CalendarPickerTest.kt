package app.coco.core.ui

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.coco.core.calendar.Calendar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarPickerTest {
  @get:Rule val rule = createComposeRule()

  /** 14 July 1990 is 23 Tir 1369. A date chosen in Shamsi stays the same day once that calendar is off. */
  @Test fun withoutShamsiThereIsOnlyTheGregorianCalendar() {
    var picked: PickedDate? = null
    rule.setContent {
      CocoTheme(CocoBrand("App", Icons.Outlined.Search, Accents.Red)) {
        CompositionLocalProvider(LocalShamsi provides false) {
          CalendarPickerDialog(PickedDate(Calendar.Jalali, 4, 23, 1369), onDismiss = {}, onPick = { picked = it }, allowNoYear = false)
        }
      }
    }
    rule.onNodeWithText("Shamsi").assertDoesNotExist()
    rule.onNodeWithText("14 July 1990").assertExists()
    rule.onNodeWithText("15").performClick()
    rule.onNodeWithText("OK").performClick()
    assertEquals(PickedDate(Calendar.Gregorian, 7, 15, 1990), picked)
  }
}
