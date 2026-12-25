package app.coco.jobs.data

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftsTest {
  @get:Rule val folder = TemporaryFolder()
  private fun drafts() = Drafts(folder.root.resolve("drafts"))

  @Test fun eachToDoKeepsItsOwnTextAcrossRestarts() {
    val before = drafts().forItem("t1", "e1")
    before.edit("Half a sen")
    before.keepWith(null)
    val later = drafts()
    assertEquals(DraftText("Half a sen", null), later.forItem("t1", "e1").state.value.written)
    assertEquals(DraftText("", "e2"), later.forItem("t2", "e2").state.value.written)
  }

  @Test fun aFailureKeepsTheText() {
    val draft = drafts().forItem("t1", "e1")
    draft.edit("Something")
    assertThrows(IOException::class.java) { runBlocking { draft.send { throw IOException() } } }
    assertTrue(draft.state.value.ready)
    assertEquals("Something", drafts().forItem("t1", "e1").state.value.written.text)
  }

  @Test fun whatWasSentIsGoneAndBackWhenThatIsUndone() = runBlocking {
    val draft = drafts().forItem("t1", "e1")
    draft.edit(" Said it.\n")
    draft.keepWith("e2")
    draft.send { assertEquals("Said it.", it); Change(listOf(1)) }
    assertEquals(DraftText("", "e1"), draft.state.value.written)
    assertFalse(drafts().forItem("t1", "e1").state.value.unsaved)
    draft.restore()
    assertEquals(DraftText(" Said it.\n", "e2"), draft.state.value.written)
    draft.send { Change(emptyList()) }
    draft.edit("Something new")
    draft.restore()
    assertEquals("what was begun since stays", "Something new", draft.state.value.written.text)
  }

  @Test fun signingOutDropsEverything() {
    val all = drafts()
    all.forItem("t1", "e1").edit("Something")
    all.clear()
    assertFalse(all.forItem("t1", "e1").state.value.unsaved)
    assertNull(folder.root.resolve("drafts").list())
  }
}
