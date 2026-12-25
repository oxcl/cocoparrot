package app.coco.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarTest {
  private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

  @Test fun messengerAndMailDrawersDecodeIntoTheSameModel() {
    val messenger = json.decodeFromString<SidebarResponse>(
      """{"groups":[{"id":"mailbox","name":"","views":[{"id":"inbox","name":"Inbox","icon":"inbox","unread":3}]},
        {"id":"lines","name":"Phone lines","views":[{"id":"line:1","name":"SIM 1","icon":"sim","unread":0,"enabled":false,
        "line":{"id":1,"deviceName":"Pixel","number":null,"online":false,"lastSeenAt":5,"canSend":true}}]}]}""",
    )
    assertEquals(3, messenger.unreadOf("inbox"))
    assertFalse(messenger.view("line:1")!!.line!!.online)
    assertFalse(messenger.view("line:1")!!.enabled)

    val mail = json.decodeFromString<SidebarResponse>(
      """{"groups":[{"id":"attention","views":[{"id":"inbox","name":"Inbox","unread":4},{"id":"archive","name":"Archive","unread":null}]},
        {"id":"importance","name":"Importance","views":[{"id":"urgent","name":"Urgent","count":7,"tier":true}]}],
        "tiers":[{"id":"urgent","name":"Urgent"}],"future":1}""",
    )
    assertEquals("", mail.groups[0].name)
    assertNull(mail.unreadOf("archive"))
    assertTrue(mail.view("urgent")!!.tier)
    assertEquals(7, mail.view("urgent")!!.badge)
    assertEquals(listOf("inbox", "archive", "urgent"), mail.allViews.map { it.id })
    assertEquals("Urgent", mail.tiers.single().name)
  }

  @Serializable private data class Flags(
    @Serializable(with = LenientBool::class) val a: Boolean = false,
    @Serializable(with = LenientTimestamp::class) val t: Long = 0,
  )

  @Test fun lenientBool() {
    assertTrue(json.decodeFromString<Flags>("""{"a":1}""").a)
    assertTrue(json.decodeFromString<Flags>("""{"a":"true"}""").a)
    assertTrue(json.decodeFromString<Flags>("""{"a":"1"}""").a)
    assertFalse(json.decodeFromString<Flags>("""{"a":0}""").a)
    assertFalse(json.decodeFromString<Flags>("""{"a":"0"}""").a)
    assertFalse(json.decodeFromString<Flags>("""{"a":false}""").a)
  }

  @Test fun lenientTimestamp() {
    assertEquals(1_700_000_000_000, json.decodeFromString<Flags>("""{"t":1700000000000}""").t)
    assertEquals(1_700_000_000_000, json.decodeFromString<Flags>("""{"t":1700000000}""").t) // seconds
    assertEquals(1_700_000_000_000, json.decodeFromString<Flags>("""{"t":"2023-11-14T22:13:20Z"}""").t)
  }
}
