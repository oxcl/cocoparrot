package app.coco.core.store

import app.coco.core.items.CocoItem
import app.coco.core.items.CocoQuery
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CocoStoreTest {
  private var clock = 1_000L
  private val db = JdbcSqlDb()
  private val store = CocoStore(db, maxItems = 10) { clock++ }

  @After fun close() = db.close()

  private fun mail(id: String, date: Long, title: String = "Subject $id", who: String = "Alice <alice@example.com>", snippet: String = "", unread: Boolean = false, account: String = "1") =
    CocoItem(
      app = "mail", id = "$account:$id", container = account, containerName = "me$account@example.com", thread = "$account:t$id", date = date,
      title = title, who = who, snippet = snippet, unread = unread, data = buildJsonObject { put("to", "me$account@example.com"); put("tier", "primary") },
    )

  private fun sms(id: String, thread: String, date: Long, body: String, who: String = "+1 (555) 123-4567") =
    CocoItem(app = "sms", id = id, container = "3", containerName = "Work", thread = thread, date = date, title = who, who = who, snippet = body)

  private fun q(raw: String, vararg extra: String) = CocoQuery.parse(raw, extra.toList())

  @Test fun putAndGet_roundTripsEveryField() {
    val m = mail("a", 10, unread = true)
    store.put(listOf(m))
    assertEquals(m, store.get("mail", "1:a"))
    assertNull(store.get("mail", "1:zzz"))
    assertNull(store.get("sms", "1:a"))
  }

  @Test fun envelopeUpdate_keepsTheLoadedBody() {
    store.put(mail("a", 10), ItemBody("the whole letter", "{\"html\":\"<p>x</p>\"}"))
    store.put(listOf(mail("a", 10, title = "Renamed", unread = true)))
    assertEquals("Renamed", store.get("mail", "1:a")!!.title)
    assertEquals(ItemBody("the whole letter", "{\"html\":\"<p>x</p>\"}"), store.body("mail", "1:a"))
    // ...and the body is still searchable after the envelope changed
    assertEquals(listOf("1:a"), store.search("mail", q("letter")).map { it.item.id })
  }

  @Test fun putBody_needsTheEnvelopeFirst() {
    assertFalse(store.putBody("mail", "1:a", ItemBody("text")))
    store.put(listOf(mail("a", 10)))
    assertNull(store.body("mail", "1:a"))
    assertTrue(store.putBody("mail", "1:a", ItemBody("text")))
    assertEquals("text", store.body("mail", "1:a")!!.text)
  }

  @Test fun search_foldsPrefixesAndChecksExactly_newestFirst() {
    store.put(
      listOf(
        mail("a", 10, title = "Café meeting"),
        mail("b", 30, title = "Lunch", snippet = "meet at the CAFE"),
        mail("c", 20, title = "Invoice", snippet = "nothing here"),
        sms("d", "3:5551234567", 40, "كتاب جديد"),
      ),
    )
    assertEquals(listOf("1:b", "1:a"), store.search("mail", q("cafe")).map { it.item.id })
    assertEquals(listOf("1:b", "1:a"), store.search("mail", q("caf mee")).map { it.item.id })
    assertEquals(listOf("1:a"), store.search("mail", q("\"cafe meeting\"")).map { it.item.id })
    assertEquals(emptyList<String>(), store.search("mail", q("cafe invoice")).map { it.item.id })
    // other apps' items never show up, and Arabic letter variants fold (ك → ک)
    assertEquals(emptyList<String>(), store.search("mail", q("کتاب")).map { it.item.id })
    assertEquals(listOf("d"), store.search("sms", q("کتاب")).map { it.item.id })
    // a phone number matches by its digits
    assertEquals(listOf("d"), store.search("sms", q("+1 555-123-4567")).map { it.item.id })
    assertEquals(listOf("d"), store.search("sms", q("(555) 123-4567")).map { it.item.id })
  }

  @Test fun search_filters() {
    store.put(
      listOf(
        mail("a", 10, who = "Bob <bob@x.com>", unread = true),
        mail("b", 20, who = "Alice <alice@example.com>", unread = true, account = "2"),
        mail("c", 30, who = "Bob <bob@x.com>"),
      ),
    )
    assertEquals(listOf("1:c", "1:a"), store.search("mail", q("from:bob")).map { it.item.id })
    assertEquals(listOf("2:b", "1:a"), store.search("mail", q("is:unread")).map { it.item.id })
    assertEquals(listOf("1:a"), store.search("mail", q("from:bob is:unread subject")).map { it.item.id })
    assertEquals(listOf("2:b"), store.search("mail", q("in:me2")).map { it.item.id })
    assertEquals(listOf("2:b"), store.search("mail", q("to:me2@")).map { it.item.id })
    assertEquals(listOf("1:c", "2:b", "1:a"), store.search("mail", q("tier:primary", "tier")).map { it.item.id })
    assertEquals(emptyList<String>(), store.search("mail", q("tier:spam", "tier")).map { it.item.id })
    assertEquals(listOf("2:b"), store.search("mail", q("account:me2", "account")).map { it.item.id })
    assertEquals(emptyList<String>(), store.search("mail", q("")))
  }

  @Test fun search_datesAndContainer_narrowBeforeTheNewestAreTaken() {
    val day = java.time.LocalDate.of(2026, 3, 1).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    store.put(listOf(mail("a", day, snippet = "flight"), mail("b", day + 86_400_000, snippet = "flight"), mail("c", day, snippet = "flight").copy(container = "2")))
    assertEquals(listOf("1:a", "1:c"), store.search("mail", q("flight before:2026-03-02")).map { it.item.id }.sorted())
    assertEquals(listOf("1:b"), store.search("mail", q("after:2026-03-02")).map { it.item.id })
    assertEquals(listOf("1:c"), store.search("mail", q("flight"), container = "2").map { it.item.id })
    assertEquals(listOf("1:c"), store.search("mail", q("after:2026-03-01"), container = "2").map { it.item.id })
  }

  @Test fun search_aContainerAlone_listsIt_newestFirst() {
    store.put(listOf(mail("a", 1), mail("b", 2, account = "2"), mail("c", 3, account = "2")))
    assertEquals(listOf("2:c", "2:b"), store.search("mail", q(""), container = "2").map { it.item.id })
    assertEquals(emptyList<String>(), store.search("mail", q("")).map { it.item.id })
  }

  @Test fun senders_areWhoWrote_newestFirst() {
    store.put(listOf(mail("a", 1, who = "Ann"), mail("b", 3, who = "Bob"), mail("c", 2, who = "Ann"), mail("d", 9, who = "Me").copy(fromMe = true)))
    assertEquals(listOf("Bob", "Ann"), store.senders("mail"))
  }

  @Test fun search_termWithPunctuation_isAPhraseOrAScan() {
    store.put(listOf(mail("a", 10, snippet = "write to bob@x.com today"), mail("b", 20, snippet = "bob x com")))
    assertEquals(listOf("1:a"), store.search("mail", q("bob@x.com")).map { it.item.id })
    // nothing for FTS to look up: the newest items are scanned and checked exactly
    store.put(listOf(mail("c", 30, snippet = "price: \$\$\$")))
    assertEquals(listOf("1:c"), store.search("mail", q("\$\$\$")).map { it.item.id })
    assertEquals("\"bob x com*\" hi*", CocoStore.ftsQuery(listOf("bob@x.com", "hi")))
    assertEquals("hi*", CocoStore.ftsQuery(listOf("hi", "@@", "1234567")))
    assertNull(CocoStore.ftsQuery(listOf("@@", "1234567")))
  }

  @Test fun lists_page1Replaces_laterPagesAppend() {
    store.putList("mail", "inbox", listOf(mail("a", 30), mail("b", 20)), append = false)
    store.putList("mail", "inbox", listOf(mail("b", 20), mail("c", 10)), append = true)
    assertEquals(listOf("1:a", "1:b", "1:c"), store.list("mail", "inbox").map { it.id })
    store.putList("mail", "inbox", listOf(mail("d", 40), mail("a", 30)), append = false)
    assertEquals(listOf("1:d", "1:a"), store.list("mail", "inbox").map { it.id })
    // the items dropped from the list are still cached
    assertEquals("1:c", store.get("mail", "1:c")!!.id)
    store.removeFromList("mail", "inbox", listOf("1:d"))
    assertEquals(listOf("1:a"), store.list("mail", "inbox").map { it.id })
    assertEquals(emptyList<CocoItem>(), store.list("mail", "never"))
  }

  @Test fun thread_oldestFirst_andReplaceDropsWhatLeftTheWindow() {
    store.put(listOf(sms("1", "c", 10, "old"), sms("2", "c", 20, "hi"), sms("3", "c", 30, "there"), sms("x", "other", 25, "elsewhere")))
    assertEquals(listOf("1", "2", "3"), store.thread("sms", "c").map { it.id })
    assertEquals(listOf("2", "3"), store.thread("sms", "c", since = 20).map { it.id })
    store.replaceThread("sms", "c", listOf(sms("3", "c", 30, "there"), sms("4", "c", 40, "new")), since = 20)
    assertEquals(listOf("1", "3", "4"), store.thread("sms", "c").map { it.id })
    assertNull(store.get("sms", "2"))
    assertEquals(emptyList<String>(), store.search("sms", q("hi")).map { it.item.id })
  }

  @Test fun setUnread_remove_values_clear() {
    store.putList("mail", "inbox", listOf(mail("a", 10, unread = true), mail("b", 20)), append = false)
    store.setUnread("mail", listOf("1:a"), false)
    assertFalse(store.get("mail", "1:a")!!.unread)
    store.remove("mail", listOf("1:a"))
    assertNull(store.get("mail", "1:a"))
    assertEquals(listOf("1:b"), store.list("mail", "inbox").map { it.id })
    assertEquals(emptyList<String>(), store.search("mail", q("\"subject a\"")).map { it.item.id })

    assertNull(store.value("mail", "sidebar"))
    store.putValue("mail", "sidebar", "{\"groups\":[]}")
    store.putValue("mail", "sidebar", "{\"groups\":[1]}")
    assertEquals("{\"groups\":[1]}", store.value("mail", "sidebar"))
    assertNull(store.value("sms", "sidebar"))
    store.removeValue("mail", "sidebar")
    assertNull(store.value("mail", "sidebar"))

    store.putValue("mail", "k", "v")
    store.clear()
    assertEquals(0, store.count("mail"))
    assertNull(store.value("mail", "k"))
    assertEquals(emptyList<CocoItem>(), store.list("mail", "inbox"))
  }

  @Test fun eviction_dropsTheLeastRecentlyTouched_downTo90Percent() {
    store.putList("mail", "inbox", (1..10).map { mail("m$it", it.toLong()) }, append = false)
    assertEquals(10, store.count("mail"))
    store.get("mail", "1:m1") // touched: survives
    store.put(listOf(mail("new", 100, snippet = "fresh")))
    assertEquals(9, store.count("mail"))
    val left = (1..10).filter { store.get("mail", "1:m$it") != null }
    assertEquals(listOf(1, 4, 5, 6, 7, 8, 9, 10), left)
    assertEquals(listOf("1:new"), store.search("mail", q("fresh")).map { it.item.id })
    assertEquals(listOf("1:m1", "1:m4", "1:m5", "1:m6", "1:m7", "1:m8", "1:m9", "1:m10"), store.list("mail", "inbox").map { it.id })
    assertEquals(JsonPrimitive("primary"), store.get("mail", "1:new")!!.data["tier"])
  }
}
