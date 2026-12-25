package app.coco.calendar.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import app.coco.calendar.CalendarBrand
import app.coco.calendar.data.CalendarRepository
import app.coco.calendar.data.LocalDb
import app.coco.calendar.data.Remote
import app.coco.calendar.event
import app.coco.calendar.own
import app.coco.calendar.rows
import app.coco.core.calendar.Zones
import app.coco.core.store.AndroidSqlDb
import app.coco.core.ui.CocoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pulling down refreshes the month, week and day, wherever the finger starts; the agenda has a button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class RefreshableTest {
  @get:Rule val rule = createComposeRule()

  private var tab by mutableIntStateOf(0)
  private val day = Zones.dayOf("2026-12-24T00:00")
  private var focus by mutableLongStateOf(day)
  private var refreshed = 0

  private fun show(first: Int) {
    tab = first
    val repo = CalendarRepository(AndroidSqlDb(ApplicationProvider.getApplicationContext(), "test.db", LocalDb.VERSION, LocalDb.SCHEMA), { 1_000L })
    runBlocking {
      repo.load()
      repo.applySync(repo.dirty(0), Remote(rows(listOf(own), listOf(event("Dentist", "2026-12-24T10:00", "2026-12-24T11:00"), event("Trip", "2026-12-23", "2026-12-26"))), null, 1))
    }
    rule.setContent {
      CompositionLocalProvider(LocalRepository provides repo, LocalRefresh provides { refreshed++; null }) {
        CocoTheme(CalendarBrand) { HomeScreen(tab, { tab = it }, focus, { focus = it }, {}, { _, _ -> }, {}, {}) }
      }
    }
    rule.waitForIdle()
  }

  /** A finger from [from] to [to], as parts of the screen's height. */
  private fun drag(from: Float, to: Float) {
    rule.onRoot().performTouchInput { swipe(Offset(width / 2f, height * from), Offset(width / 2f, height * to), 600) }
    rule.waitForIdle()
  }

  @Test fun theMonth() {
    show(0)
    drag(0.3f, 0.7f)
    assertEquals("on the grid", 1, refreshed)
    drag(0.65f, 0.95f)
    assertEquals("on the day's events", 2, refreshed)
    drag(0.7f, 0.3f)
    assertEquals("not upwards", 2, refreshed)
    assertEquals(day, focus)
  }

  @Test fun theWeek() {
    show(1)
    drag(0.15f, 0.6f)
    assertEquals("on the days' names", 1, refreshed)
  }

  @Test fun theDay_onlyOnceItsHoursAreAtTheTop() {
    show(2)
    drag(0.5f, 0.6f)
    assertEquals("the hours scroll first", 0, refreshed)
    repeat(3) { drag(0.4f, 0.8f) }
    refreshed = 0
    drag(0.4f, 0.8f)
    assertEquals(1, refreshed)
  }

  @Test fun theAgenda_withAButton() {
    show(3)
    rule.onNodeWithContentDescription("Refresh").performClick()
    rule.waitForIdle()
    assertEquals(1, refreshed)
  }
}
