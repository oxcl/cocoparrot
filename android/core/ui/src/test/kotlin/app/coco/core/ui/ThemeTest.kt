package app.coco.core.ui

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
  private val icon = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).build()

  @Test fun everyTextIsReadable_inEveryThemeAndColour() {
    for ((name, accent) in Accents.all + Accents.choices) for ((dark, black) in listOf(false to false, true to false, true to true)) {
      val s = cocoColorScheme(CocoBrand(name, icon, accent), dark, black)
      val n = neutrals(dark, black)
      val c = colorsOf(CocoBrand(name, icon, accent), dark, black)
      val card = n.card
      val pairs = mapOf(
        "ink on the page" to (s.onBackground to s.background),
        "ink on a card" to (s.onSurface to card),
        "secondary text on the page" to (s.onSurfaceVariant to s.background),
        "secondary text on a card" to (s.onSurfaceVariant to card),
        "secondary text on a tint" to (s.onSurfaceVariant to s.primaryContainer),
        "accent on the page" to (s.primary to s.background),
        "accent on a card" to (s.primary to card),
        "accent on a tint" to (s.primary to s.primaryContainer),
        "error on a tint" to (s.error to s.primaryContainer),
        "a destructive button" to (s.error to s.errorContainer),
        "text on the accent" to (s.onPrimary to s.primary),
        "text on a tint" to (s.onPrimaryContainer to s.primaryContainer),
        "error on the page" to (s.error to s.background),
        "error on a card" to (s.error to card),
        "text on a filled button" to (c.onFill to c.fill),
        "a chat's own message" to (c.onMine to c.mine),
        "secondary text on a floating bar" to (n.inkMuted to n.muted),
        "initials" to (n.onAvatar to n.avatar),
        "text on an error" to (s.onErrorContainer to s.errorContainer),
      )
      for ((what, p) in pairs) assertTrue("$name, dark=$dark, black=$black: $what is ${contrast(p.first, p.second)}", contrast(p.first, p.second) >= 4.5f)
    }
  }

  @Test fun theAccentIsTheOnlyColourOfABrand() {
    val red = CocoBrand("Red", icon, Accents.Red)
    val s = cocoColorScheme(red, dark = false)
    assertEquals(Accents.Red.light, s.primary)
    assertEquals(Accents.Red.dark, cocoColorScheme(red, dark = true).primary)
    assertEquals(LightNeutrals.page, s.background)
    assertEquals(cocoColorScheme(CocoBrand("Green", icon, Accents.Green), dark = false).background, s.background)
    assertEquals(0xFFA83232.toInt(), red.notificationColor)
  }

  @Test fun textOnAPaleAccentIsDark() {
    assertEquals(LightNeutrals.card, onAccent(Accents.Orange.light))
    assertEquals(DarkNeutrals.page, onAccent(Accents.Orange.dark))
  }
}
