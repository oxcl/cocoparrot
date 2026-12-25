package app.coco.core.items

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** The vectors shared with @coco/items (TypeScript): the phone and the servers must fold and parse identically. */
class FixturesTest {
  private fun cases(name: String) =
    Json.parseToJsonElement(File(System.getProperty("coco.fixtures"), name).readText()).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

  private fun JsonObject.strings(k: String) = this[k]!!.jsonArray.map { it.jsonPrimitive.content }

  @Test fun normalize() {
    for (c in cases("normalize.json")) {
      assertEquals(c["input"]!!.jsonPrimitive.content, c["output"]!!.jsonPrimitive.content, TextFold.normalize(c["input"]!!.jsonPrimitive.content))
    }
  }

  @Test fun query() {
    for (c in cases("query.json")) {
      val input = c["input"]!!.jsonPrimitive.content
      val want = c["output"]!!.jsonObject
      val got = CocoQuery.parse(input, c["extraKeys"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList())
      assertEquals(input, want.strings("terms"), got.terms)
      assertEquals(input, want.strings("from"), got.from)
      assertEquals(input, want.strings("to"), got.to)
      assertEquals(input, want.strings("with"), got.with)
      assertEquals(input, want.strings("in"), got.`in`)
      assertEquals(input, want["unread"]!!.jsonPrimitive.boolean, got.unread)
      assertEquals(input, want["sent"]!!.jsonPrimitive.boolean, got.sent)
      assertEquals(input, want["received"]!!.jsonPrimitive.boolean, got.received)
      assertEquals(input, want["after"]!!.jsonPrimitive.contentOrNull, got.after)
      assertEquals(input, want["before"]!!.jsonPrimitive.contentOrNull, got.before)
      assertEquals(input, want["extra"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } }, got.extra)
    }
  }

  @Test fun highlights() {
    assertEquals(listOf(0..3), TextFold.highlights("Café au lait", listOf("cafe")))
    assertEquals(listOf(0..2), TextFold.highlights("علي آمد", listOf("علی")))
  }
}
