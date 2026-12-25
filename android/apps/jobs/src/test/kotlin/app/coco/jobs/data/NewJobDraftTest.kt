package app.coco.jobs.data

import app.coco.core.common.MemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewJobDraftTest {
  @Test fun theOnlyAddressInATextIsFound() {
    assertEquals("https://example.org/jobs/1", sharedAddress("Look at this job: https://example.org/jobs/1."))
    assertEquals("https://example.org/a_(b)", sharedAddress("https://example.org/a_(b)"))
    assertEquals("https://example.org/a", sharedAddress("A job (https://example.org/a)"))
    assertEquals("the same address twice is one", "https://example.org/a", sharedAddress("https://example.org/a\nhttps://example.org/a"))
    assertEquals("https://example.org/a", sharedAddress(" example.org/a "))
    assertNull(sharedAddress("https://example.org/a https://example.org/b"))
    assertNull(sharedAddress("We make maps. Apply now."))
    assertNull(sharedAddress("alex@example.org"))
    assertNull(sharedAddress(""))
  }

  @Test fun aLinkWithAFewWordsIsALinkAndAnAdIsNot() {
    assertTrue(isLink("Kotlin developer at Example Maps\nhttps://example.org/jobs/1"))
    assertFalse(isLink("We make maps. ".repeat(40) + "Apply at https://example.org/jobs/1"))
    assertFalse(isLink("We make maps."))
  }

  @Test fun whatIsSentFollowsTheTextUnlessTheOwnerChose() {
    val drafts = NewJobDraft(MemoryKeyValueStore())
    drafts.start("See https://example.org/jobs/1")
    assertEquals("https://example.org/jobs/1", drafts.state.value!!.ready()!!.url)
    drafts.sendAs(link = false)
    drafts.edit("See https://example.org/jobs/12")
    val job = drafts.state.value!!.ready()!!
    assertNull(job.url)
    assertEquals("See https://example.org/jobs/12", job.posting)
    drafts.start("")
    assertNull(drafts.state.value!!.ready())
  }

  @Test fun aSharedTextOutlivesTheAppAndGetsANewIdWhenItIsChanged() {
    val kv = MemoryKeyValueStore()
    NewJobDraft(kv).start("https://example.org/jobs/1")
    val later = NewJobDraft(kv)
    val id = later.state.value!!.id
    assertEquals("https://example.org/jobs/1", later.state.value!!.text)
    later.edit("https://example.org/jobs/2")
    assertNotEquals(id, later.state.value!!.id)
    later.clear()
    assertNull(NewJobDraft(kv).state.value)
  }
}
