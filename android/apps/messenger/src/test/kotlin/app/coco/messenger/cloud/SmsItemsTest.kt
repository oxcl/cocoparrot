package app.coco.messenger.cloud

import app.coco.core.items.CocoQuery
import app.coco.core.items.ItemText
import app.coco.core.items.matches
import app.coco.core.store.CocoStore
import app.coco.core.store.JdbcSqlDb
import app.coco.messenger.data.SmsMessage
import app.coco.messenger.data.Attachment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messenger's messages on the shared item model: the thread cache on core:store and the phone's SMS as search items. */
class SmsItemsTest {
  private val db = JdbcSqlDb()
  private val store = CocoStore(db)

  @After fun close() = db.close()

  private val conv = ConversationInfo(
    id = "3:5559876543", lineId = 3, line = "Work", lineOnline = true, canSend = true, canOrganize = true,
    address = "+1 (555) 987-6543", addressKey = "5559876543", unread = 1, readUntil = 25, starred = false, pinned = false, archived = false,
  )

  private fun msg(id: String, date: Long, body: String, fromMe: Boolean = false, spam: Boolean = false) =
    CloudMessage(id = id, date = date, body = body, type = if (fromMe) 2 else 1, fromMe = fromMe, status = if (fromMe) "sent" else "received", spam = spam, trashed = false)

  @Test fun aCloudMessage_isAnItem_andComesBack() {
    val m = msg("d1:7", 30, "Café at noon?")
    val item = m.toCocoItem(conv)
    assertEquals("sms", item.app)
    assertEquals("d1:7", item.id)
    assertEquals("3", item.container)
    assertEquals("Work", item.containerName)
    assertEquals("3:5559876543", item.thread)
    assertEquals("+1 (555) 987-6543", item.who)
    assertTrue("newer than readUntil", item.unread)
    assertFalse(msg("d1:6", 20, "old").toCocoItem(conv).unread)
    assertFalse(msg("d1:8", 40, "mine", fromMe = true).toCocoItem(conv).unread)
    assertEquals(m, item.toCloudMessage())
  }

  @Test fun anMms_keepsWhoWroteItAndItsPictures() {
    val m = msg("d1:-7", 30, "Picture\nLook").copy(sender = "5550001", attachments = listOf(Attachment("image/png", id = "x", state = Attachment.WAITING)))
    assertEquals(m, m.toCocoItem(conv).toCloudMessage())
  }

  @Test fun theThreadCache_keepsAConversationInTheStore() {
    assertNull(ThreadCache.read(store, conv.id))
    val pending = listOf(PendingSend("p1", "on its way", "queued", createdAt = 50))
    val thread = ThreadResponse(conv, listOf(msg("d1:1", 10, "hi"), msg("d1:2", 20, "buy now", spam = true), msg("d1:3", 30, "Café at noon?", fromMe = true)), pending, hasMore = true)
    ThreadCache.write(store, thread)
    assertEquals(thread, ThreadCache.read(store, conv.id))
    // the messages are searchable items; spam is shown in the chat but not found
    assertEquals(listOf("d1:3", "d1:1"), store.search("sms", CocoQuery.parse("+15559876543")).map { it.item.id })
    assertEquals(emptyList<String>(), store.search("sms", CocoQuery.parse("buy")).map { it.item.id })

    // an older message found by search isn't part of the cached window
    store.put(listOf(msg("d1:0", 5, "long ago").toCocoItem(conv)))
    assertEquals(thread, ThreadCache.read(store, conv.id))

    // a fresh copy drops what left the window (deleted on the phone it came from)
    val fresh = ThreadResponse(conv, listOf(msg("d1:1", 10, "hi"), msg("d1:4", 40, "see you")), emptyList(), hasMore = true)
    ThreadCache.write(store, fresh)
    assertEquals(fresh, ThreadCache.read(store, conv.id))
    assertNull(store.get("sms", "d1:3"))
    assertEquals("d1:0", store.get("sms", "d1:0")!!.id)

    // the whole conversation (no more pages): everything else cached of it is gone
    ThreadCache.write(store, fresh.copy(hasMore = false))
    assertNull(store.get("sms", "d1:0"))
  }

  @Test fun thePhonesOwnSms_areItems_withTheSameIdsAsTheCloud() {
    val incoming = SmsMessage(id = 7, threadId = 12, address = "+1 (555) 987-6543", body = "Café meeting at noon", date = 30, type = 1, read = false, subId = 2)
    val registered = phoneSmsItem(incoming, deviceId = "d1", lineId = 3, lineName = "Work")
    assertEquals("d1:7", registered.id)
    assertEquals("3:5559876543", registered.thread)
    assertEquals("3", registered.container)
    assertTrue(registered.unread)
    assertFalse(registered.fromMe)

    val sent = SmsMessage(id = 8, threadId = 12, address = "5559876543", body = "ok", date = 31, type = 2, read = true)
    val local = phoneSmsItem(sent, deviceId = null, lineId = 0, lineName = "")
    assertEquals("local:8", local.id)
    assertEquals("0:5559876543", local.thread)
    assertEquals("", local.container)
    assertTrue(local.fromMe)
    assertFalse(local.unread)

    // matched like the server: folded text, the sender as written and its digits
    val h = ItemText.haystack(registered)
    for (q in listOf("NOON cafe", "987-6543", "+15559876543", "(555) 987", "from:555")) assertTrue(q, CocoQuery.parse(q).matches(registered, h))
    for (q in listOf("cafe dinner", "is:unread ok", "")) assertFalse(q, CocoQuery.parse(q).matches(registered, h))
    assertTrue(CocoQuery.parse("to:5559876543").matches(local))
  }
}
