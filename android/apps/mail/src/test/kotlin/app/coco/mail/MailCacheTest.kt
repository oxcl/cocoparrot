package app.coco.mail

import app.coco.core.items.CocoQuery
import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mail on the shared item model and the on-device cache: lists, bodies and search hits kept for offline. */
class MailCacheTest {
  private val db = JdbcSqlDb()
  private val store = CocoStore(db)
  private var serverUp = true
  private val engine = MockEngine { req ->
    if (!serverUp) return@MockEngine respondError(HttpStatusCode.ServiceUnavailable)
    assertEquals("/api/messages/1/m1", req.url.encodedPath)
    respond(
      """{"id":"m1","threadId":"t1","labels":["INBOX","UNREAD"],"subject":"Quarterly","from":"Bob <bob@x.com>","text":"The quarterly numbers are attached.","html":"<p>The quarterly numbers</p>"}""",
      headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )
  }
  private val cache = MailCache(store, MailApi("https://mail.test", null, engine))

  @After fun close() = db.close()

  private fun item(id: String, date: Long, subject: String = "Hello $id", unread: Int = 0, account: Int = 1) = MailItem(
    account_id = account, account_email = "me$account@x.com", id = id, thread_id = "t$id", internal_date = date, subject = subject,
    from_addr = "Bob <bob@x.com>", to_addr = "me$account@x.com", snippet = "snippet $id", unread = unread, tier = "primary",
  )

  @Test fun mailItem_and_cocoItem_mapBothWays() {
    val m = item("m1", 42, unread = 1)
    val c = m.toCocoItem()
    assertEquals("mail", c.app)
    assertEquals("1:m1", c.id)
    assertEquals("1", c.container)
    assertEquals("me1@x.com", c.containerName)
    assertEquals("1:tm1", c.thread)
    assertEquals("Hello m1", c.title)
    assertEquals("Bob <bob@x.com>", c.who)
    assertTrue(c.unread)
    assertEquals(m, c.toMailItem())
    // no thread id: the message is its own thread; empty fields come back as null
    val bare = MailItem(account_id = 2, id = "x", internal_date = 1)
    assertEquals("2:x", bare.toCocoItem().thread)
    assertEquals(bare.copy(thread_id = "x"), bare.toCocoItem().toMailItem())
  }

  @Test fun cachedDraftsAreThePersonsOwn_butNeitherSentNorReceived() = runTest {
    val drafts = View("DRAFT", "Drafts")
    cache.putList(drafts, listOf(item("d", 3, subject = "dinner").copy(labels = listOf("DRAFT"))), append = false)
    cache.putList(View("SENT", "Sent"), listOf(item("s", 2, subject = "dinner").copy(labels = listOf("SENT"))), append = false)
    cache.putList(View("inbox", "Inbox"), listOf(item("r", 1, subject = "dinner").copy(labels = listOf("INBOX"))), append = false)
    suspend fun ids(query: String) = store.search(MAIL_APP, CocoQuery.parse(query)).map { it.item.id }
    assertEquals(listOf("1:r"), ids("is:received dinner"))
    assertEquals(listOf("1:s"), ids("is:sent dinner"))
    // still so after the row went through the list's model
    assertTrue(cache.list(drafts).single().toCocoItem().fromMe)
  }

  @Test fun viewsAndFolders_haveTheirOwnLists() {
    val keys = listOf(View("inbox", "Inbox"), View("INBOX", "Inbox · a", account = 1), View("f1", "F", account = 1, folderId = "f1"), View("INBOX", "Inbox · b", account = 2)).map { it.listKey() }
    assertEquals(keys.size, keys.toSet().size)
    assertNotEquals(View("inbox", "Inbox").listKey(), View("inbox", "x", account = 1).listKey())
  }

  @Test fun listPages_areKeptPerView() = runTest {
    val inbox = View("inbox", "Inbox")
    cache.putList(inbox, listOf(item("a", 3), item("b", 2)), append = false)
    cache.putList(inbox, listOf(item("c", 1)), append = true)
    cache.putList(View("unread", "Unread"), listOf(item("b", 2)), append = false)
    assertEquals(listOf("a", "b", "c"), cache.list(inbox).map { it.id })
    assertEquals(listOf("b"), cache.list(View("unread", "Unread")).map { it.id })
    assertEquals(item("a", 3), cache.list(inbox).first())
    cache.removeFromList(inbox, item("b", 2))
    assertEquals(listOf("a", "c"), cache.list(inbox).map { it.id })
    assertEquals(emptyList<MailItem>(), cache.list(View("all", "All")))
  }

  @Test fun anOpenedMessage_isKept_searchableByBody_andWorksOffline() = runTest {
    val m1 = item("m1", 10, subject = "Quarterly", unread = 1)
    assertNull(cache.cachedMessage(1, "m1"))
    val fetched = cache.message(m1)
    assertEquals(fetched, cache.cachedMessage(1, "m1"))
    serverUp = false
    assertEquals("<p>The quarterly numbers</p>", cache.cachedMessage(1, "m1")!!.html)
    // the body's words find it on the phone
    assertEquals(listOf("1:m1"), store.search(MAIL_APP, CocoQuery.parse("attached")).map { it.item.id })
    assertEquals(listOf("1:m1"), store.search(MAIL_APP, CocoQuery.parse("numbers tier:primary is:unread", MAIL_QUERY_KEYS)).map { it.item.id })

    cache.setSeen(m1, true)
    assertFalse(cache.cachedMessage(1, "m1")!!.unread)
    assertFalse(store.get(MAIL_APP, "1:m1")!!.unread)
    cache.updateMessage(m1) { it.copy(labels = it.labels + "STARRED") }
    assertTrue(cache.cachedMessage(1, "m1")!!.starred)

    cache.clear()
    assertNull(cache.cachedMessage(1, "m1"))
  }
}
