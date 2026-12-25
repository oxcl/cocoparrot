package app.coco.core.ui

import app.coco.core.common.MemoryKeyValueStore
import app.coco.core.model.SidebarGroup
import app.coco.core.model.SidebarResponse
import app.coco.core.model.SidebarView
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SidebarControllerTest {
  private val kv = MemoryKeyValueStore()
  private var answer = sidebar(SidebarView("inbox", "Inbox", unread = 3), SidebarView("line:7", "Work", unread = 1))
  private var offline = false
  private val fallback = sidebar(SidebarView("inbox", "Inbox"))

  private fun sidebar(vararg views: SidebarView) = SidebarResponse(listOf(SidebarGroup("main", "", views.toList())))

  private fun controller(withFallback: SidebarResponse? = null) = SidebarController(kv, defaultView = "inbox", fallback = withFallback) {
    if (offline) throw java.io.IOException("offline")
    answer
  }

  @Test fun beforeTheFirstAnswer_theFallbackOrNothing() {
    assertNull(controller().sidebar.value)
    assertEquals(fallback, controller(fallback).sidebar.value)
    assertEquals("inbox", controller().selected.value)
  }

  @Test fun theLastAnswer_andTheSelection_surviveARestart_andWorkOffline() = runTest {
    val c = controller()
    c.refresh()
    c.select("line:7")
    offline = true
    val restarted = controller(fallback)
    assertEquals(answer, restarted.sidebar.value)
    assertEquals("line:7", restarted.selected.value)
    try {
      restarted.refresh()
      fail("expected offline")
    } catch (_: java.io.IOException) {
    }
    assertEquals(answer, restarted.sidebar.value)
  }

  @Test fun anEmptyOrRefusedAnswer_keepsTheLastOne() = runTest {
    val c = controller()
    c.refresh()
    val good = answer
    answer = SidebarResponse()
    c.refresh()
    assertEquals(good, c.sidebar.value)
    answer = sidebar(SidebarView("inbox", "Inbox", unread = 9))
    c.refresh(accept = { false })
    assertEquals(good, c.sidebar.value)
    assertEquals(good, controller().sidebar.value)
  }

  @Test fun aSelectedViewThatIsGone_fallsBackToTheDefault() = runTest {
    val c = controller()
    c.refresh()
    c.select("line:7")
    answer = sidebar(SidebarView("inbox", "Inbox"))
    c.refresh()
    assertEquals("inbox", c.selected.value)
    assertEquals("inbox", controller().selected.value)
  }

  @Test fun update_changesCountsHere_andIsKept() = runTest {
    val c = controller()
    c.refresh()
    c.update { s -> s.copy(groups = s.groups.map { g -> g.copy(views = g.views.map { it.copy(unread = 0) }) }) }
    assertEquals(0, c.sidebar.value!!.unreadOf("inbox"))
    assertEquals(0, controller().sidebar.value!!.unreadOf("inbox"))
  }

  @Test fun clear_forgetsEverything() = runTest {
    val c = controller(fallback)
    c.refresh()
    c.select("line:7")
    c.clear()
    assertEquals(fallback, c.sidebar.value)
    assertEquals("inbox", c.selected.value)
    assertNull(kv.getString(SidebarController.KEY_RESPONSE))
    assertNull(kv.getString(SidebarController.KEY_SELECTED))
  }
}
