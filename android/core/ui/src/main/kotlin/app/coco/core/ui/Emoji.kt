package app.coco.core.ui

import android.content.Context
import android.graphics.Paint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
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
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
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
import app.coco.core.items.TextFold
import java.text.BreakIterator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One emoji: what it is called, more words to find it by, and the same in the five skin tones where it has them. */
internal class Emoji(val text: String, val name: String, words: String = "", val tones: List<String> = emptyList()) {
  /** As a search compares them. */
  val nameWords = wordsOf(name)
  val words = wordsOf(words)
}

private fun wordsOf(s: String) = TextFold.normalize(s).split(NOT_A_WORD).filter { it.isNotEmpty() }
private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")

/** Those with every word of [query], or the beginning of one: first whose name is that or begins with it, then
 * whose name has it, then the rest. */
internal fun List<EmojiGroup>.search(query: String): List<Emoji> {
  val asked = wordsOf(query)
  if (asked.isEmpty()) return emptyList()
  fun rank(e: Emoji): Int? = when {
    e.nameWords == asked -> 0
    e.nameWords.size >= asked.size && asked.indices.all { e.nameWords[it].startsWith(asked[it]) } -> 1
    asked.all { q -> q in e.nameWords || q in e.words } -> 2
    asked.all { q -> e.nameWords.any { it.startsWith(q) } } -> 3
    asked.all { q -> e.nameWords.any { it.startsWith(q) } || e.words.any { it.startsWith(q) } } -> 4
    else -> null
  }
  return flatMap { it.emoji }.mapNotNull { e -> rank(e)?.let { e to it } }.sortedBy { it.second }.map { it.first }
}

internal class EmojiGroup(val name: String, val emoji: List<Emoji>)

/** Unicode's list (assets/emoji.txt) in its own order, without what [drawn] says the phone has no picture for. */
internal fun readEmoji(lines: Sequence<String>, drawn: (String) -> Boolean): List<EmojiGroup> {
  val groups = ArrayList<Pair<String, ArrayList<Emoji>>>()
  for (line in lines) when {
    line.startsWith("!") || line.isEmpty() -> Unit
    line.startsWith("# ") -> groups += line.drop(2) to ArrayList()
    else -> line.split('\t').let { if (drawn(it[0])) groups.last().second += Emoji(it[0], it[1], it[2], it.drop(3)) }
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

/**
 * Every emoji of this phone, in the place of the keyboard: a page for each group, to swipe between or to pick from the row
 * above. Held, a hand or a person offers its skin tones. While [searching] there is a field instead, and what it finds under
 * it, in whatever room the keyboard leaves.
 */
@Composable
internal fun EmojiPanel(onPick: (String) -> Unit, onBackspace: () -> Unit, searching: Boolean, onSearch: (Boolean) -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  // As it was when the panel opened: the page doesn't move under the finger.
  val recent = remember { EmojiBook.recent(context) }
  val all by produceState(emptyList<EmojiGroup>()) { value = EmojiBook.groups(context) }
  if (all.isEmpty()) return // for a moment, the first time
  val groups = remember(all) { if (recent.isEmpty()) all else listOf(EmojiGroup(RECENT_NAME, recent.map { Emoji(it, it) })) + all }
  val pages = rememberPagerState { groups.size }
  fun pick(emoji: String) {
    EmojiBook.used(context, emoji)
    onPick(emoji)
  }
  if (searching) return EmojiSearch(all, groups.first().emoji, ::pick, { onSearch(false) }, modifier)
  Column(modifier) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      groups.forEachIndexed { i, g ->
        val chosen = i == pages.currentPage
        Box(
          Modifier.weight(1f).height(44.dp).clip(CircleShape).combinedClickable { scope.launch { pages.animateScrollToPage(i) } }.semantics { selected = chosen },
          contentAlignment = Alignment.Center,
        ) {
          Box(Modifier.size(32.dp).background(if (chosen) CocoTheme.colors.quiet else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(iconOf(g.name), g.name, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.run { if (chosen) onSurface else onSurfaceVariant })
          }
        }
      }
      IconButton(onBackspace, Modifier.size(44.dp)) { Icon(Icons.AutoMirrored.Outlined.Backspace, "Delete", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    HorizontalPager(pages, Modifier.weight(1f), key = { groups[it].name }) { page ->
      EmojiGrid(groups[page].emoji, ::pick) {
        item(span = { GridItemSpan(maxLineSpan) }, contentType = "search") {
          Row(
            Modifier.padding(horizontal = 4.dp, vertical = 4.dp).clip(CircleShape).background(CocoTheme.colors.quiet).clickable { onSearch(true) }.heightIn(min = 40.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Search emoji", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
  }
}

/** [first] shows until something is typed. */
@Composable
private fun EmojiSearch(all: List<EmojiGroup>, first: List<Emoji>, onPick: (String) -> Unit, onClose: () -> Unit, modifier: Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  val found = remember(all, query) { if (query.isBlank()) first else all.search(query) }
  Column(modifier) {
    SearchInputBar(
      query, { query = it }, "Search emoji", atBottom = true, focusRequester = focus,
      leading = { IconButton(onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "All emoji") } },
    )
    if (found.isEmpty()) Text("No emoji for that", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else key(query) { EmojiGrid(found, onPick, Modifier.weight(1f)) } // a new search starts at its top
  }
}

@Composable
private fun EmojiGrid(emoji: List<Emoji>, onPick: (String) -> Unit, modifier: Modifier = Modifier, header: LazyGridScope.() -> Unit = {}) =
  LazyVerticalGrid(GridCells.Adaptive(44.dp), modifier.fillMaxSize().padding(horizontal = 8.dp)) {
    header()
    items(emoji, key = { it.text }, contentType = { "emoji" }) { EmojiCell(it, onPick) }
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
