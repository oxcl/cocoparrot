package app.coco.core.ui

import android.content.Context
import android.graphics.Paint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.EmojiFlags
import androidx.compose.material.icons.outlined.EmojiFoodBeverage
import androidx.compose.material.icons.outlined.EmojiNature
import androidx.compose.material.icons.outlined.EmojiObjects
import androidx.compose.material.icons.outlined.EmojiPeople
import androidx.compose.material.icons.outlined.EmojiSymbols
import androidx.compose.material.icons.outlined.EmojiTransportation
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.text.BreakIterator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One emoji: what it is called, and the same in the five skin tones where it has them. */
internal class Emoji(val text: String, val name: String, val tones: List<String>)

internal class EmojiGroup(val name: String, val emoji: List<Emoji>)

/** Unicode's list (assets/emoji.txt) in its own order, without what [drawn] says the phone has no picture for. */
internal fun readEmoji(lines: Sequence<String>, drawn: (String) -> Boolean): List<EmojiGroup> {
  val groups = ArrayList<Pair<String, ArrayList<Emoji>>>()
  for (line in lines) when {
    line.startsWith("!") || line.isEmpty() -> Unit
    line.startsWith("# ") -> groups += line.drop(2) to ArrayList()
    else -> line.split('\t').let { if (drawn(it[0])) groups.last().second += Emoji(it[0], it[1], it.drop(2)) }
  }
  return groups.filter { it.second.isNotEmpty() }.map { EmojiGroup(it.first, it.second) }
}

/** The emoji of this phone, and what the person does with them: the last ones used, and the skin tone chosen for each. */
internal object EmojiBook {
  private const val RECENT = "recent"
  private const val MOST = 32
  private var groups: List<EmojiGroup>? = null

  /** Whether the phone has a picture for it. A test has no fonts to ask. */
  internal var drawn: (String) -> Boolean = Paint()::hasGlyph

  private fun prefs(context: Context) = context.getSharedPreferences("coco_emoji", Context.MODE_PRIVATE)

  suspend fun groups(context: Context): List<EmojiGroup> = groups ?: withContext(Dispatchers.IO) {
    context.assets.open("emoji.txt").bufferedReader().useLines { readEmoji(it, drawn) }
  }.also { groups = it }

  fun recent(context: Context): List<String> = prefs(context).getString(RECENT, null)?.split(' ').orEmpty()

  fun used(context: Context, emoji: String) =
    prefs(context).edit().putString(RECENT, (listOf(emoji) + (recent(context) - emoji)).take(MOST).joinToString(" ")).apply()

  /** [emoji] as it was last chosen. */
  fun toned(context: Context, emoji: Emoji): String = if (emoji.tones.isEmpty()) emoji.text else prefs(context).getString(emoji.text, null) ?: emoji.text

  fun choose(context: Context, emoji: Emoji, toned: String) = prefs(context).edit().putString(emoji.text, toned).apply()
}

/** [text] in the place of what is selected, with the cursor after it. */
internal fun TextFieldValue.insert(text: String): TextFieldValue =
  TextFieldValue(this.text.replaceRange(selection.min, selection.max, text), TextRange(selection.min + text.length))

/** Without what is selected, or else without the character before the cursor: a whole emoji, however many parts it has. */
internal fun TextFieldValue.backspace(): TextFieldValue {
  if (!selection.collapsed) return insert("")
  if (selection.min == 0) return this
  val from = BreakIterator.getCharacterInstance().also { it.setText(text) }.preceding(selection.min)
  return TextFieldValue(text.removeRange(from, selection.min), TextRange(from))
}

private const val RECENT_NAME = "Recently used"

private fun iconOf(group: String): ImageVector = when (group) {
  RECENT_NAME -> Icons.Outlined.Schedule
  "People & Body" -> Icons.Outlined.EmojiPeople
  "Animals & Nature" -> Icons.Outlined.EmojiNature
  "Food & Drink" -> Icons.Outlined.EmojiFoodBeverage
  "Travel & Places" -> Icons.Outlined.EmojiTransportation
  "Activities" -> Icons.Outlined.EmojiEvents
  "Objects" -> Icons.Outlined.EmojiObjects
  "Symbols" -> Icons.Outlined.EmojiSymbols
  "Flags" -> Icons.Outlined.EmojiFlags
  else -> Icons.Outlined.EmojiEmotions
}

/** Every emoji of this phone, in the place of the keyboard: a row of groups, and under it one long list. Held, a hand or a person offers its skin tones. */
@Composable
internal fun EmojiPanel(onPick: (String) -> Unit, onBackspace: () -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  // As it was when the panel opened: the list doesn't move under the finger.
  val recent = remember { EmojiBook.recent(context) }
  val groups by produceState(emptyList<EmojiGroup>()) {
    val all = EmojiBook.groups(context)
    value = if (recent.isEmpty()) all else listOf(EmojiGroup(RECENT_NAME, recent.map { Emoji(it, it, emptyList()) })) + all
  }
  /** Where each group's heading is in the list. */
  val starts = remember(groups) { groups.runningFold(0) { at, g -> at + 1 + g.emoji.size }.dropLast(1) }
  val open by remember(starts) { derivedStateOf { starts.indexOfLast { it <= grid.firstVisibleItemIndex }.coerceAtLeast(0) } }
  fun pick(emoji: String) {
    EmojiBook.used(context, emoji)
    onPick(emoji)
  }
  if (groups.isEmpty()) return // for a moment, the first time
  Column(modifier) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      groups.forEachIndexed { i, g ->
        val chosen = i == open
        Box(
          Modifier.weight(1f).height(44.dp).clip(CircleShape).combinedClickable { scope.launch { grid.scrollToItem(starts[i]) } }.semantics { selected = chosen },
          contentAlignment = Alignment.Center,
        ) {
          Box(Modifier.size(32.dp).background(if (chosen) CocoTheme.colors.quiet else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(iconOf(g.name), g.name, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.run { if (chosen) onSurface else onSurfaceVariant })
          }
        }
      }
      IconButton(onBackspace, Modifier.size(44.dp)) { Icon(Icons.AutoMirrored.Outlined.Backspace, "Delete", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.weight(1f).padding(horizontal = 8.dp), state = grid) {
      groups.forEach { g ->
        item(key = g.name, span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
          Text(g.name, Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(g.emoji, key = { "${g.name} ${it.text}" }, contentType = { "emoji" }) { EmojiCell(it, ::pick) }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(emoji: Emoji, onPick: (String) -> Unit) {
  val context = LocalContext.current
  var shown by remember { mutableStateOf(EmojiBook.toned(context, emoji)) }
  var choosing by remember { mutableStateOf(false) }
  val hold = if (emoji.tones.isEmpty()) null else ({ choosing = true })
  Box {
    Glyph(shown, emoji.name, { onPick(shown) }, hold)
    if (choosing) DropdownMenu(true, { choosing = false }) {
      Row(Modifier.padding(horizontal = 6.dp)) {
        (listOf(emoji.text) + emoji.tones).forEach { tone ->
          Glyph(tone, emoji.name, { choosing = false; shown = tone; EmojiBook.choose(context, emoji, tone); onPick(tone) })
        }
      }
    }
  }
}

/** One emoji to tap: a picture, so it doesn't grow with the size of the text. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Glyph(emoji: String, name: String, onClick: () -> Unit, onHold: (() -> Unit)? = null) = Box(
  Modifier.size(44.dp).clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = onHold, onClick = onClick).clearAndSetSemantics {
    contentDescription = name
    onClick { onClick(); true }
    if (onHold != null) onLongClick("Skin tones") { onHold(); true }
  },
  contentAlignment = Alignment.Center,
) { Text(emoji, fontSize = with(LocalDensity.current) { 27.dp.toSp() }, maxLines = 1, softWrap = false) }
