package app.coco.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop

/** One tab at the bottom of a home screen; [dot] marks it with a small badge. */
data class BottomTab(val label: String, val icon: ImageVector, val dot: Boolean = false)

/** The button in the middle of the tabs: the one thing people do most in the app (writing a mail). */
data class TabAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/**
 * The floating bar with the tabs of a Coco app. With an [action] that button stands in the exact middle and the tabs are
 * icons only (an even number of them, so that both sides are alike); without one every tab has its word under it.
 */
@Composable
fun BottomTabBar(tabs: List<BottomTab>, selected: Int, onSelect: (Int) -> Unit, action: TabAction? = null) {
  FloatingBar(Modifier.selectableGroup()) {
    tabs.forEachIndexed { i, tab ->
      if (action != null && i == tabs.size / 2) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { MiddleButton(action) }
      Tab(tab, i == selected, labelled = action == null) { onSelect(i) }
    }
  }
}

@Composable
private fun RowScope.Tab(tab: BottomTab, selected: Boolean, labelled: Boolean, onClick: () -> Unit) {
  Column(
    Modifier.weight(1f).clip(MaterialTheme.shapes.medium).selectable(selected, role = Role.Tab, onClick = onClick).heightIn(min = 52.dp).padding(vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
  ) {
    CompositionLocalProvider(LocalContentColor provides if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) {
      BadgedBox(badge = { if (tab.dot) Badge() }) { Icon(tab.icon, tab.label.takeIf { !labelled }, Modifier.size(25.dp)) }
      if (labelled) BarLabel(tab.label)
    }
  }
}

@Composable
private fun MiddleButton(action: TabAction) {
  Surface(action.onClick, Modifier.size(56.dp), shape = CircleShape, color = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill) {
    Box(contentAlignment = Alignment.Center) { Icon(action.icon, action.label, Modifier.size(26.dp)) }
  }
}

/**
 * How much of the bottom of the screen the floating bar covers, 0 without one. What scrolls goes on behind the bar, down
 * to the edge, and has this much room after its end ([aboveBar]).
 */
val LocalBarSpace = compositionLocalOf { 0.dp }

/** [padding] of a list's content with room at the end for the floating bar. */
@Composable
fun aboveBar(padding: PaddingValues): PaddingValues {
  val direction = LocalLayoutDirection.current
  return PaddingValues(
    padding.calculateStartPadding(direction), padding.calculateTopPadding(),
    padding.calculateEndPadding(direction), padding.calculateBottomPadding() + LocalBarSpace.current,
  )
}

/**
 * A Scaffold for the screens of a [TabbedHome], and for one with its own bar that [floats]. The content reaches the bottom
 * edge, behind the bar (its padding has no bottom), and ends with room for it: [CocoPagedList] and [FormScaffold] do that
 * by themselves, any other list with [aboveBar]. The button and the messages stand above the bar. Without a floating bar
 * it is a plain Scaffold.
 */
@Composable
fun CocoScaffold(
  topBar: @Composable () -> Unit = {},
  bottomBar: @Composable () -> Unit = {},
  snackbarHost: @Composable () -> Unit = {},
  floatingActionButton: @Composable () -> Unit = {},
  floats: Boolean = false,
  content: @Composable (PaddingValues) -> Unit,
) {
  val covered = LocalBarSpace.current
  val direction = LocalLayoutDirection.current
  val system = ScaffoldDefaults.contentWindowInsets
  Scaffold(
    topBar = topBar,
    bottomBar = bottomBar,
    snackbarHost = snackbarHost,
    floatingActionButton = floatingActionButton,
    contentWindowInsets = if (covered == 0.dp) system else system.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(bottom = covered)),
  ) { padding ->
    if (!floats && covered == 0.dp) content(padding)
    else CompositionLocalProvider(LocalBarSpace provides padding.calculateBottomPadding()) {
      content(PaddingValues(padding.calculateStartPadding(direction), padding.calculateTopPadding(), padding.calculateEndPadding(direction), 0.dp))
    }
  }
}

/** The rounded bar that floats above the bottom edge, over what is behind it, and holds the tabs, a selection's actions or the reply button. */
@Composable
fun FloatingBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
  Surface(
    modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp).fillMaxWidth(),
    shape = RoundedCornerShape(26.dp),
    color = CocoTheme.colors.bar,
    border = BorderStroke(1.dp, CocoTheme.colors.divider),
    shadowElevation = 6.dp,
  ) {
    Row(Modifier.heightIn(min = 68.dp).padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, content = content)
  }
}

/**
 * The floating bar of an open item: its [primary] act (Reply) as a wide filled button with the word beside its icon, and
 * the [others] after it, each with its word under the icon.
 */
@Composable
fun ItemActionBar(primary: SelectionAction?, others: List<SelectionAction>) = FloatingBar {
  if (primary != null) Surface(
    primary.onClick, Modifier.weight(1.7f).padding(start = 1.dp, end = 4.dp).alpha(if (primary.enabled) 1f else 0.4f),
    enabled = primary.enabled, shape = MaterialTheme.shapes.medium, color = CocoTheme.colors.fill, contentColor = CocoTheme.colors.onFill,
  ) {
    Row(Modifier.heightIn(min = 54.dp).padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
      Icon(primary.icon, null)
      Text(primary.label, style = MaterialTheme.typography.titleMedium)
    }
  }
  others.forEach { BarButton(it, Modifier.weight(1f)) }
}

/** Any other controls along the bottom of a screen, on the page itself. */
@Composable
fun BottomStrip(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  Surface(modifier, color = MaterialTheme.colorScheme.background) { Column(Modifier.navigationBarsPadding(), content = content) }
}

/** The buttons of a screen that has something to do, at the bottom within the thumb's reach: the main one last and widest. */
@Composable
fun ActionBar(content: @Composable RowScope.() -> Unit) = BottomStrip {
  Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

/**
 * A home screen made of whole screens, one per tab: each [content] brings its own [CocoScaffold] (title, buttons), keeps its
 * scroll position while another tab is shown, and Back goes to the first tab before leaving. A sideways swipe goes to the
 * tab beside it, unless the screens need that gesture themselves ([swipe] off: a calendar's months). [action] is the button
 * in the middle of the tabs; it is no tab, so a swipe passes it by. While something is selected in a list, its
 * [selectionActions] take the place of the tabs.
 *
 * [onSelect] says which tab is shown now, however it was reached; [onTap] that a tab itself was tapped, also the open one
 * (to raise the keyboard on a search tab, which a swipe past it must not do).
 */
@Composable
fun TabbedHome(
  tabs: List<BottomTab>,
  selected: Int,
  onSelect: (Int) -> Unit,
  selectionActions: List<SelectionAction>? = null,
  action: TabAction? = null,
  swipe: Boolean = true,
  onTap: (Int) -> Unit = {},
  content: @Composable (Int) -> Unit,
) {
  val pager = rememberPagerState(selected) { tabs.size }
  val focus = LocalFocusManager.current
  val wanted by rememberUpdatedState(selected)
  val report by rememberUpdatedState(onSelect)
  LaunchedEffect(selected) { if (pager.settledPage != selected) pager.scrollToPage(selected) }
  LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.drop(1).collect { if (it != wanted) report(it) } }
  // A field on the tab left behind lets go of the keyboard.
  LaunchedEffect(pager) { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) focus.clearFocus() } }
  BackHandler(enabled = selected != 0 && selectionActions == null) { onSelect(0) }
  Scaffold(
    bottomBar = {
      if (selectionActions != null) SelectionBar(selectionActions)
      else BottomTabBar(tabs, pager.currentPage, { focus.clearFocus(); onSelect(it); onTap(it) }, action)
    },
    contentWindowInsets = WindowInsets(0),
  ) { padding ->
    CompositionLocalProvider(LocalBarSpace provides padding.calculateBottomPadding()) {
      HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = swipe && selectionActions == null) { content(it) }
    }
  }
}
