package app.coco.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The bold title of a part of a page, with a button to add to that part ([addLabel]). */
@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier, addLabel: String? = null, onAdd: () -> Unit = {}) {
  Row(modifier.fillMaxWidth().padding(start = 4.dp, top = if (addLabel == null) 12.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    if (addLabel != null) TextButton(onClick = onAdd) {
      Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
      Text(addLabel, Modifier.padding(start = 4.dp))
    }
  }
}

/** Facts (what it is, what it says) under each other in one card with thin lines between them; the values can be copied. */
@Composable
fun FactGroup(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
  if (facts.isEmpty()) return
  CocoCard(modifier) {
    facts.forEachIndexed { i, (label, value) ->
      if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
      Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer { Text(value) }
      }
    }
  }
}

/** An outlined icon on a pale rounded square: what a card is about. In the app's accent unless [tone] is given. It decorates. */
@Composable
fun IconTile(icon: ImageVector, modifier: Modifier = Modifier, tone: Tone? = null) {
  val (fill, ink) = tone?.colors() ?: MaterialTheme.colorScheme.run { primaryContainer to primary }
  Box(modifier.size(42.dp).background(fill, MaterialTheme.shapes.medium), contentAlignment = Alignment.Center) {
    Icon(icon, null, Modifier.size(22.dp), tint = ink)
  }
}

/**
 * One fact with a small quiet icon that says what it is (a place, a salary); [description] says it to who can't see it.
 * The icon stays with the first line when the text wraps.
 */
@Composable
fun IconLine(icon: ImageVector, text: String, modifier: Modifier = Modifier, description: String? = null) {
  val style = MaterialTheme.typography.bodyMedium
  val line = with(LocalDensity.current) { style.lineHeight.toDp() }
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.size(width = 18.dp, height = line), contentAlignment = Alignment.Center) {
      Icon(icon, description, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(text, style = style)
  }
}

/** Something to read that is set apart inside a card: a draft, a source, a before and after. [label] says what it is. */
@Composable
fun Inset(label: String, modifier: Modifier = Modifier, tone: Tone = Tones.Neutral, content: @Composable ColumnScope.() -> Unit) {
  val (fill, ink) = tone.colors()
  Column(
    modifier.fillMaxWidth().background(fill, MaterialTheme.shapes.small).padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = ink)
    content()
  }
}
