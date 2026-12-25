package app.coco.core.push

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The payload of docs/SHARED.md §5, as `@coco/items` itemPush / syncPush / noticePush send it. */
class PushPayloadTest {
  private val smsPush = mapOf(
    "kind" to "item",
    "app" to "sms",
    "id" to "dev1:42",
    "container" to "7",
    "containerName" to "Work SIM",
    "thread" to "7:5551234567",
    "date" to "1734500000000",
    "unread" to "true",
    "data" to """{"lineId":7,"addressKey":"5551234567","address":"+1 555 123 4567","deviceId":"dev1","localId":42,"type":1}""",
    "title" to "+1 555 123 4567",
    "who" to "+1 555 123 4567",
    "snippet" to "Your code is 123456",
  )

  @Test fun anItemPush_becomesTheCocoItem() {
    val item = (PushPayload.parse(smsPush) as PushMessage.Item).item
    assertEquals("sms", item.app)
    assertEquals("dev1:42", item.id)
    assertEquals("7", item.container)
    assertEquals("Work SIM", item.containerName)
    assertEquals("7:5551234567", item.thread)
    assertEquals(1734500000000L, item.date)
    assertEquals("+1 555 123 4567", item.who)
    assertEquals("Your code is 123456", item.snippet)
    assertTrue(item.unread)
    assertFalse(item.fromMe)
    assertEquals(JsonPrimitive(7), item.data["lineId"])
    assertEquals("5551234567", item.data["addressKey"]!!.jsonPrimitive.content)
  }

  @Test fun withPreviewsOff_theContentIsEmpty_butTheIdsAreThere() {
    val item = PushPayload.item(smsPush - "title" - "who" - "snippet")!!
    assertEquals("", item.title)
    assertEquals("", item.who)
    assertEquals("", item.snippet)
    assertEquals("7:5551234567", item.thread)
  }

  @Test fun missingIds_orBadData_areHandled() {
    assertNull(PushPayload.item(smsPush - "app"))
    assertNull(PushPayload.item(smsPush - "id"))
    assertNull(PushPayload.item(smsPush - "thread"))
    val lenient = PushPayload.item(smsPush + mapOf("data" to "not json", "date" to "soon", "unread" to "0"), now = 99)!!
    assertTrue(lenient.data.isEmpty())
    assertEquals(99L, lenient.date)
    assertFalse(lenient.unread)
    assertTrue(PushPayload.item(smsPush + ("unread" to "1"))!!.unread)
  }

  @Test fun syncNoticeAndOtherKinds() {
    assertEquals(PushMessage.Sync("sms"), PushPayload.parse(mapOf("kind" to "sync", "app" to "sms")))
    assertEquals(
      PushMessage.Notice("mail", "storage", "Storage is 90% full"),
      PushPayload.parse(mapOf("kind" to "notice", "app" to "mail", "notice" to "storage", "message" to "Storage is 90% full")),
    )
    assertEquals(PushMessage.Other("later", mapOf("kind" to "later")), PushPayload.parse(mapOf("kind" to "later")))
    assertNull(PushPayload.parse(mapOf("type" to "message")))
  }
}
