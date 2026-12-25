package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One of the suite's label colours: a muted fill with text of the same colour, and a full one for dots. */
@Immutable
data class Tone(val fill: Color, val text: Color, val fillDark: Color, val textDark: Color, val dot: Color)

/**
 * The fixed palette behind everything coloured by its name: label pills, the dots in the drawer. [of] always
 * gives a name the same colour, on the web too, so a label's dot, its pill and its page agree.
 */
object Tones {
  val Green = Tone(Color(0xFFE1DDA0), Color(0xFF4B5419), Color(0xFF555B27), Color(0xFFEEF0C8), Color(0xFF8A9A3B))
  val Red = Tone(Color(0xFFF3CBB8), Color(0xFF8A2727), Color(0xFF7A403D), Color(0xFFFBE0DA), Color(0xFFD1504A))
  val Blue = Tone(Color(0xFFCFDCCB), Color(0xFF2B535D), Color(0xFF3E5F66), Color(0xFFDCEBEA), Color(0xFF5F95A5))
  val Amber = Tone(Color(0xFFF3DC9B), Color(0xFF6E4A05), Color(0xFF6E5320), Color(0xFFF8E6BD), Color(0xFFD8A657))
  val Violet = Tone(Color(0xFFEBCFC9), Color(0xFF743F61), Color(0xFF6B4860), Color(0xFFF6DDE6), Color(0xFFA9698A))
  val Teal = Tone(Color(0xFFD3E0BA), Color(0xFF2F5F43), Color(0xFF43604F), Color(0xFFDDEFDD), Color(0xFF89B482))
  val Orange = Tone(Color(0xFFF7D2A8), Color(0xFF85400A), Color(0xFF7A4A2A), Color(0xFFFBE0CB), Color(0xFFE78A4E))
  val Pink = Tone(Color(0xFFF0C9C2), Color(0xFF7E2F45), Color(0xFF74474F), Color(0xFFFADFE2), Color(0xFFD3869B))

  /** For what has no colour of its own: "Undone", "New", a quiet label. No name gets it. */
  val Neutral = Tone(LightNeutrals.muted, Color(0xFF5A4A3E), DarkNeutrals.divider, Color(0xFFD5C4A1), LightNeutrals.border)

  val all = listOf(Green, Red, Blue, Amber, Violet, Teal, Orange, Pink)

  /** Mail's importances have colours that say something: urgent is red (workers/mail/public/state.js has the same). */
  private val fixed = mapOf("urgent" to Red, "important" to Orange, "normal" to Blue, "updates" to Teal, "noise" to Amber, "disposable" to Violet)

  fun of(name: String): Tone = fixed[name.trim().lowercase()] ?: all[Math.floorMod(name.trim().lowercase().hashCode(), all.size)]
}

/** A tone's fill and the text on it, for the mode the screen is in. */
@Composable
@ReadOnlyComposable
fun Tone.colors(): Pair<Color, Color> = if (CocoTheme.colors.dark) fillDark to textDark else fill to text

/** A label: a small coloured pill. Its colour follows its text unless [tone] is given. */
@Composable
fun LabelPill(text: String, modifier: Modifier = Modifier, tone: Tone = Tones.of(text)) {
  val (fill, ink) = tone.colors()
  Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    color = ink,
    modifier = modifier.background(fill, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 2.dp),
  )
}

/** The initials an avatar shows: of the first and the last word, null when the name has no letters (a phone number). */
fun initials(name: String): String? {
  val words = name.substringBefore('@').split(Regex("[\\s._-]+")).mapNotNull { w -> w.codePoints().toArray().firstOrNull()?.takeIf(Character::isLetter) }
  val first = words.firstOrNull() ?: return null
  // Two Arabic-script letters side by side would join into a word: one is enough.
  val joins = Character.UnicodeScript.of(first) == Character.UnicodeScript.ARABIC
  val picked = if (words.size > 1 && !joins) listOf(first, words.last()) else listOf(first)
  return picked.joinToString("") { String(Character.toChars(Character.toUpperCase(it))) }
}

/** A person as a round picture: their initials on the one quiet colour everyone has, a contact icon for a bare number. */
@Composable
fun CocoAvatar(name: String, modifier: Modifier = Modifier, size: Dp = 40.dp) {
  val ink = CocoTheme.colors.onAvatar
  val letters = remember(name) { initials(name) }
  Box(modifier.size(size).clip(CircleShape).background(CocoTheme.colors.avatar), contentAlignment = Alignment.Center) {
    if (letters == null) {
      Icon(Icons.Outlined.Person, null, tint = ink, modifier = Modifier.size(size * 0.56f))
    } else {
      // Decoration beside the name: sized by the circle, not by the phone's font size, and not read aloud.
      val fontSize = with(LocalDensity.current) { (size * 0.36f).toSp() }
      Text(letters, color = ink, fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
    }
  }
}
