package app.coco.messenger.notify

import app.coco.core.items.CocoItem
import app.coco.core.push.PushPayload
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsRefTest {
  /** What the messenger server pushes for an SMS that arrived on another phone ("dev1"). */
  private val pushed = PushPayload.item(
    mapOf(
      "kind" to "item", "app" to "sms", "id" to "dev1:42", "container" to "7", "containerName" to "Work", "thread" to "7:5551234567",
      "date" to "1000", "unread" to "true", "who" to "+1 555 123 4567", "title" to "+1 555 123 4567", "snippet" to "hi",
      "data" to """{"lineId":7,"addressKey":"5551234567","address":"+1 555 123 4567","deviceId":"dev1","localId":42,"type":1}""",
    ),
  )!!

  @Test fun anSmsFromAnotherPhone_isRemote_inItsConversation() {
    val r = SmsRef.of(pushed, ownDeviceId = "dev2")
    assertEquals(7, r.lineId)
    assertEquals("5551234567", r.addressKey)
    assertEquals("+1 555 123 4567", r.address)
    assertFalse(r.local)
    assertNull(r.localId)
  }

  @Test fun theSameItem_isLocal_onThePhoneItArrivedOn() {
    val r = SmsRef.of(pushed, ownDeviceId = "dev1")
    assertTrue(r.local)
    assertEquals(42L, r.localId)
  }

  @Test fun anSmsOnThisPhoneWhileSignedOut_hasItsSmsThread() {
    val item = CocoItem(
      app = SMS_APP, id = "local:9", container = "", thread = MessengerItems.localThread(3), date = 5, title = "12345", who = "12345", snippet = "x",
      data = buildJsonObject { put("lineId", -1); put("addressKey", "12345"); put("address", "12345"); put("localId", 9); put("threadId", 3); put("subId", 1) },
    )
    val r = SmsRef.of(item, ownDeviceId = null)
    assertEquals(-1, r.lineId)
    assertEquals(3L, r.threadId)
    assertEquals(1, r.subId)
    assertEquals(9L, r.localId)
    assertTrue(r.local)
  }

  @Test fun withoutData_theThreadStillNamesTheConversation() {
    val r = SmsRef.of(pushed.copy(data = buildJsonObject {}), ownDeviceId = null)
    assertEquals(7, r.lineId)
    assertEquals("5551234567", r.addressKey)
    assertEquals("+1 555 123 4567", r.address)
    assertFalse(r.local)
  }
}
