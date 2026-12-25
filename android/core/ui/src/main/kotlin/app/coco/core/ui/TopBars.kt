package app.coco.core.ui

import androidx.compose.material.icons.outlined.Menu
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The app's icon, a plain line drawing, and its name: the head of the drawer, of sign-in and of a question asked over other apps. */
@Composable
fun BrandName(modifier: Modifier = Modifier, name: String = CocoTheme.brand.appName, icon: Dp = 26.dp, style: TextStyle = MaterialTheme.typography.titleLarge) {
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Icon(CocoTheme.brand.icon, null, Modifier.size(icon))
    Text(name, style = style, modifier = Modifier.padding(start = 10.dp))
  }
}

/**
 * The bar at the top of every screen, on the page's colour: [navigation] (menu, back), the title and [actions]. It grows with
 * its title, so a long name or a large font is shown whole.
 */
@Composable
internal fun TopBar(navigation: (@Composable () -> Unit)?, actions: @Composable RowScope.() -> Unit, title: @Composable () -> Unit) = BarRow(4.dp) {
  navigation?.invoke()
  Box(Modifier.weight(1f).padding(start = if (navigation != null) 4.dp else 20.dp, end = 4.dp)) { title() }
  // A row of their own: a menu among the actions opens at its button, not at the bar's start.
  Row(verticalAlignment = Alignment.CenterVertically, content = actions)
}

@Composable
private fun BarRow(side: Dp, content: @Composable RowScope.() -> Unit) = Surface(color = MaterialTheme.colorScheme.background) {
  Row(
    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
      .heightIn(min = 60.dp).padding(horizontal = side, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}

/**
 * The bar of a home screen with a sidebar: the menu button that opens it ([onOpen]). The app's name stands in the sidebar only:
 * the page begins with its own large title ([ListHeading]).
 */
@Composable
fun SidebarTopBar(onOpen: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) = TopBar({ IconButton(onOpen) { Icon(Icons.Outlined.Menu, "Menu") } }, actions) {}

/** The largest size from [largest] down to 15 sp at which no word of a title is broken in two; a word too long even for that is broken. */
private data class WholeWords(val largest: Int) : TextAutoSize {
  override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
    // A large title is rather a little smaller than on two lines.
    for (size in largest downTo 22) if (performLayout(constraints, text, size.sp).lineCount == 1) return size.sp
    for (size in largest downTo 16) {
      val lines = performLayout(constraints, text, size.sp)
      if ((0 until lines.lineCount - 1).none { splitsAWord(text, lines.getLineEnd(it)) }) return size.sp
    }
    return 15.sp
  }

  private fun splitsAWord(text: AnnotatedString, at: Int) = text[at - 1].isLetterOrDigit() && text[at].isLetterOrDigit()
}

/** A screen's title, shown whole: a long name gets smaller letters, and breaks after a hyphen, before a word is broken. */
@Composable
private fun BarTitle(title: String, large: Boolean) = Text(
  title.breakable(),
  Modifier.semantics { heading() },
  style = MaterialTheme.typography.run { if (large) headlineMedium.copy(lineHeight = 1.2.em) else titleLarge.copy(lineHeight = 1.3.em) },
  autoSize = WholeWords(if (large) 30 else 18),
)

/**
 * The bar of any other screen: its [title], an optional [subtitle] under it and an [avatar] before it. Without a way back it is a
 * tab, and its title is large, in the book face. With [onTitle] a tap on the title does something ([titleAction] says what), which
 * a small arrow shows.
 */
@Composable
fun CocoTopBar(
  title: String,
  onBack: (() -> Unit)? = null,
  subtitle: String? = null,
  avatar: (@Composable () -> Unit)? = null,
  navigation: (@Composable () -> Unit)? = onBack?.let { back -> { IconButton(back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } } },
  onTitle: (() -> Unit)? = null,
  titleAction: String? = null,
  actions: @Composable RowScope.() -> Unit = {},
) = TopBar(navigation, actions) {
  val tap = if (onTitle == null) Modifier else Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClickLabel = titleAction, role = Role.Button, onClick = onTitle)
  Row(tap, verticalAlignment = Alignment.CenterVertically) {
    if (avatar != null) {
      avatar()
      Spacer(Modifier.width(12.dp))
    }
    Column(Modifier.weight(1f, fill = false)) {
      BarTitle(title, large = navigation == null)
      if (!subtitle.isNullOrEmpty()) Text(subtitle, Modifier.padding(top = if (navigation == null) 2.dp else 0.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (onTitle != null) Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.padding(start = 4.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/**
 * The large title of a list, at its top, and under it how many of its items are [unread] and what else there is to say.
 */
@Composable
fun ListHeading(title: String, unread: Int = 0, subtitle: String? = null) {
  Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 12.dp)) {
    Text(title, style = MaterialTheme.typography.headlineLarge)
    val facts = listOfNotNull("${countLabel(unread)} unread".takeIf { unread > 0 }, subtitle?.takeIf { it.isNotEmpty() })
    facts.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)) }
  }
}

/** This name with a place to break after each hyphen, so that a long double name wraps there and not inside a word. */
fun String.breakable() = replace("-", "-\u200B")
