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
    val before = drafts().forItem("t1")
    before.edit("Half a sen")
    val later = drafts()
    assertEquals("Half a sen", later.forItem("t1").state.value.text)
    assertEquals("", later.forItem("t2").state.value.text)
  }

  @Test fun aFailureKeepsTheText() {
    val draft = drafts().forItem("t1")
    draft.edit("Something")
    assertThrows(IOException::class.java) { runBlocking { draft.send { throw IOException() } } }
    assertTrue(draft.state.value.ready)
    assertEquals("Something", drafts().forItem("t1").state.value.text)
  }

  @Test fun whatWasSentIsGoneAndBackWhenThatIsUndone() = runBlocking {
    val draft = drafts().forItem("t1")
    draft.edit(" Said it.\n")
    draft.send { assertEquals("Said it.", it); Change(listOf(1)) }
    assertEquals("", draft.state.value.text)
    assertFalse(drafts().forItem("t1").state.value.unsaved)
    draft.restore()
    assertEquals(" Said it.\n", draft.state.value.text)
    draft.send { Change(emptyList()) }
    draft.edit("Something new")
    draft.restore()
    assertEquals("what was begun since stays", "Something new", draft.state.value.text)
  }

  @Test fun aTextFromBeforeTheLastStartCountsAsUnsent() {
    assertFalse(drafts().unsaved())
    drafts().forItem("t1").edit("Something")
    assertTrue(drafts().unsaved())
    drafts().forItem("t1").edit(" ")
    assertFalse(drafts().unsaved())
  }

  @Test fun signingOutDropsEverything() {
    val all = drafts()
    all.forItem("t1").edit("Something")
    all.clear()
    assertFalse(all.forItem("t1").state.value.unsaved)
    assertNull(folder.root.resolve("drafts").list())
  }
}
