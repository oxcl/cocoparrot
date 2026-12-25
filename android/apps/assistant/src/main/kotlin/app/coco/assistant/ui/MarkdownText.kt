package app.coco.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.coco.assistant.chat.Block
import app.coco.assistant.chat.blocks
import app.coco.assistant.chat.inline
import app.coco.assistant.chat.rightToLeft
import app.coco.core.ui.CocoTheme

/** What Coco wrote, with its headings, lists and code. */
@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier) {
  val parts = remember(markdown) { blocks(markdown) }
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { parts.forEach { BlockView(it) } }
}

@Composable
private fun BlockView(block: Block) = when (block) {
  is Block.Paragraph -> Words(block.text, Modifier.fillMaxWidth())
  is Block.Heading -> Text(styled(block.text), Modifier.fillMaxWidth().padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
  is Block.Item -> InItsDirection(block.text) {
    Row(Modifier.padding(start = 18.dp * block.depth.coerceAtMost(4))) {
      Text(block.marker, Modifier.widthIn(min = 18.dp).padding(end = 6.dp))
      Words(block.text, Modifier.weight(1f))
    }
  }
  is Block.Quote -> InItsDirection(block.text) {
    Row(Modifier.height(IntrinsicSize.Min)) {
      Box(Modifier.width(3.dp).fillMaxHeight().background(CocoTheme.colors.divider))
      Words(block.text, Modifier.weight(1f).padding(start = 10.dp))
    }
  }
  is Block.Code -> CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = CocoTheme.colors.card) {
      Text(block.text, Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, softWrap = false)
    }
  }
  Block.Line -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = CocoTheme.colors.divider)
}

/** A list's marker and a quote's line stand on the side where the text begins. */
@Composable
private fun InItsDirection(text: String, content: @Composable () -> Unit) =
  CompositionLocalProvider(LocalLayoutDirection provides if (rightToLeft(text)) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)

@Composable
private fun Words(text: String, modifier: Modifier) = Text(styled(text), modifier)

@Composable
private fun styled(text: String) = inline(text, link = MaterialTheme.colorScheme.primary, code = CocoTheme.colors.card)
