package app.coco.core.ai

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases shared with the web's detector (packages/ai-sdk/web/translate.js), so both make the same guess. */
class LanguageDetectorTest {
  private val fixtures = Json.parseToJsonElement(File(System.getProperty("coco.fixtures"), "languages.json").readText()).jsonObject

  private fun cases(name: String): List<JsonObject> = fixtures.getValue(name).jsonArray.map { it.jsonObject }.also { assertTrue(it.isNotEmpty()) }

  private fun JsonElement.string(): String? = jsonPrimitive.contentOrNull

  @Test fun detect() {
    for (c in cases("detect")) {
      val text = c.getValue("text").string()!!
      assertEquals(text, c.getValue("lang").string(), LanguageDetector.detect(text))
    }
  }

  @Test fun aConversationIsItsMajority() {
    for (c in cases("dominant")) {
      val texts = c.getValue("texts").jsonArray.map { it.string()!! }
      assertEquals("$texts", c.getValue("lang").string(), LanguageDetector.dominant(texts))
    }
  }
}
