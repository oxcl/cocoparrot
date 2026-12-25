package app.coco.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The phone and the web are one design: the colours here are those of packages/web-ui/src/theme.ts. */
class TokensTest {
  private val web = File(System.getProperty("coco.webTheme")!!).readText()

  private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

  /** The first `key: { … }` of the web's file, as its names and colours. */
  private fun block(key: String): Map<String, String> =
    Regex("""\b$key: \{([^}]*)\}""").find(web)!!.groupValues[1].let { body ->
      Regex(""""?([\w-]+)"?: "(#\w{6})"""").findAll(body).associate { it.groupValues[1] to it.groupValues[2] }
    }

  @Test fun theAccentsAreTheSame() {
    for ((name, a) in Accents.all) assertEquals(name, mapOf("light" to hex(a.light), "dark" to hex(a.dark), "fill" to hex(a.fill), "ink" to hex(a.ink)), block(name))
  }

  @Test fun theNeutralsAreTheSame() {
    for ((mode, n) in mapOf("light" to LightNeutrals, "dark" to DarkNeutrals, "lightPaper" to LightPaper, "darkPaper" to DarkPaper)) {
      val colours = mapOf(
        "page" to n.page, "surface" to n.card, "sunken" to n.muted, "divider" to n.divider, "border" to n.border,
        "ink" to n.ink, "muted" to n.inkMuted, "danger" to n.error, "danger-tint" to n.errorTint,
        "avatar" to n.avatar, "on-avatar" to n.onAvatar,
      )
      assertEquals(mode, colours.mapValues { hex(it.value) }, block(mode))
    }
  }

  @Test fun theTonesAreTheSame_inTheSameOrder() {
    val pairs = Regex("""\["(#\w{6})", "(#\w{6})"\]""").findAll(web).map { it.groupValues[1] to it.groupValues[2] }.toList()
    assertEquals(Tones.all.map { hex(it.fill) to hex(it.text) } + Tones.all.map { hex(it.fillDark) to hex(it.textDark) }, pairs)
    val dots = Regex("""DOTS = \[(.*)\]""").find(web)!!.groupValues[1]
    assertEquals(Tones.all.map { hex(it.dot) }, Regex("#\\w{6}").findAll(dots).map { it.value }.toList())
  }

  // The same names and numbers as in packages/web-ui/test/web-ui.test.tsx.
  @Test fun aNameHasTheSameToneAsOnTheWeb() =
    assertEquals(TONES_OF, listOf("Mia Thompson", "Irancell", "علی رضایی", "Work 🦜").map { Tones.all.indexOf(Tones.of(it)) })

  private companion object {
    val TONES_OF = listOf(7, 0, 3, 5)
  }
}
