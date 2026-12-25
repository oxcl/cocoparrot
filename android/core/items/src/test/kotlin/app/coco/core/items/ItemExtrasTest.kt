package app.coco.core.items

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ItemExtrasTest {
  private val item = CocoItem(
    app = "sms", id = "d:1", container = "7", containerName = "Work", thread = "7:555", date = 1734500000000, title = "Hello",
    who = "+1 555", snippet = "Body", unread = true,
    data = buildJsonObject { put("lineId", 7); put("localId", "42"); put("addressKey", "555") },
  )

  @Test fun anItem_travelsInAnIntentAsJson() {
    assertEquals(item, ItemJson.decode(ItemJson.encode(item)))
    assertNull(ItemJson.decode("{broken"))
    assertNull(ItemJson.decode(null))
  }

  @Test fun whoName_isTheDisplayName() {
    assertEquals("Ann Lee", item.copy(who = "\"Ann Lee\" <ann@x.org>").whoName)
    assertEquals("ann@x.org", item.copy(who = "<ann@x.org>").whoName)
    assertEquals("+1 555", item.whoName)
  }

  @Test fun dataFields_numbersOrStrings() {
    assertEquals(7, item.dataInt("lineId"))
    assertEquals(42L, item.dataLong("localId"))
    assertEquals("555", item.dataString("addressKey"))
    assertEquals("7", item.dataString("lineId"))
    assertNull(item.dataInt("missing"))
  }

  @Test fun text_isTitleAndSnippet() {
    assertEquals("Hello\nBody", item.text)
    assertEquals("Body", item.copy(title = "").text)
  }
}
