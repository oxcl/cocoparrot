package app.coco.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The list every Coco screen uses, its rows in rounded blocks ([rowBlocks], one per [group]): pull to refresh, the next page when the end comes near ([onLoadMore] while
 * [hasMore]), a spinner at the bottom while it loads, [emptyText] (or [empty]) when there's nothing, and room for a FAB.
 * [header] adds banners above the items (offline notice …). Items that are cards ([ItemCard]) lie apart on the page itself: [cards].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> CocoPagedList(
  items: List<T>,
  key: (T) -> Any,
  modifier: Modifier = Modifier,
  refreshing: Boolean = false,
  onRefresh: (() -> Unit)? = null,
  hasMore: Boolean = false,
  loadingMore: Boolean = hasMore,
  onLoadMore: () -> Unit = {},
  emptyText: String? = null,
  cards: Boolean = false,
  group: ((T) -> String)? = null,
  state: LazyListState = rememberLazyListState(),
  contentPadding: PaddingValues = if (cards) PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp) else PaddingValues(top = 4.dp, bottom = 96.dp),
  header: LazyListScope.() -> Unit = {},
  empty: (@Composable () -> Unit)? = null,
  footer: LazyListScope.() -> Unit = {},
  itemContent: @Composable LazyItemScope.(T) -> Unit,
) {
  val nearEnd by remember {
    derivedStateOf {
      val info = state.layoutInfo
      isNearEnd(info.visibleItemsInfo.lastOrNull()?.index ?: 0, info.totalItemsCount)
    }
  }
  LaunchedEffect(nearEnd, items.size, hasMore) { if (nearEnd && hasMore && items.isNotEmpty()) onLoadMore() }

  // A lazy list keeps the row you were looking at when rows appear above it. At the very top that hides the new
  // ones (a refresh answering after the cached list was drawn, an offline banner): a list that rests at the top and
  // is moved without a scroll stays at the top instead. Rows can come in from the header lambda, which doesn't
  // recompose this function, so this watches the list itself.
  LaunchedEffect(state) {
    // Come back to further down, it opens there and stays there.
    var atTop = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
    snapshotFlow { Triple(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, state.isScrollInProgress) }
      .collect { (index, offset, scrolling) ->
        val top = index == 0 && offset == 0
        when {
          scrolling -> atTop = top
          top -> atTop = true
          atTop -> state.scrollToItem(0)
        }
      }
  }

  val list = @Composable {
    androidx.compose.foundation.lazy.LazyColumn(
      state = state,
      modifier = Modifier.fillMaxSize(),
      contentPadding = aboveBar(contentPadding),
      verticalArrangement = if (cards) Arrangement.spacedBy(8.dp) else Arrangement.Top,
    ) {
      header()
      if (items.isEmpty() && !refreshing) {
        if (empty != null) item(key = "coco-empty") { empty() }
        else if (emptyText != null) item(key = "coco-empty") { EmptyState(emptyText) }
      }
      if (cards) items(items, key = key, itemContent = itemContent) else rowBlocks(items, key, group, itemContent)
      footer()
      if (loadingMore && items.isNotEmpty()) item(key = "coco-more") { LoadingFooter() }
    }
  }
  val refreshable = @Composable {
    if (onRefresh != null) PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) { list() }
    else list()
  }
  Box(modifier.fillMaxSize()) { refreshable() }
}

/** Whether the row being drawn is the last of its block, which has no line under it. */
internal val LocalLastRow = compositionLocalOf { false }

/**
 * [items] as rows in rounded blocks that lie apart on the page. Neighbours with the same [group] ("Today") share a block
 * with that name in a strip at its top; without [group] they are all one block.
 */
fun <T> LazyListScope.rowBlocks(items: List<T>, key: (T) -> Any, group: ((T) -> String)? = null, itemContent: @Composable LazyItemScope.(T) -> Unit) {
  items(items.size, key = { key(items[it]) }) { i ->
    val name = group?.invoke(items[i])
    val first = i == 0 || (group != null && group(items[i - 1]) != name)
    val last = i == items.lastIndex || (group != null && group(items[i + 1]) != name)
    if (CocoTheme.colors.paper) {
      // No blocks: the rows stand on the page, a group's name quietly over them.
      Column(Modifier.padding(horizontal = 10.dp).fillMaxWidth()) {
        if (first && name != null) Text(name, Modifier.padding(start = 14.dp, end = 14.dp, top = if (i == 0) 8.dp else 26.dp, bottom = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CompositionLocalProvider(LocalLastRow provides last) { itemContent(items[i]) }
      }
      return@items
    }
    val r = 14.dp
    val shape = RoundedCornerShape(topStart = if (first) r else 0.dp, topEnd = if (first) r else 0.dp, bottomStart = if (last) r else 0.dp, bottomEnd = if (last) r else 0.dp)
    Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = if (last) 10.dp else 0.dp).fillMaxWidth().clip(shape).background(CocoTheme.colors.card)) {
      if (first && name != null) {
        Text(name, Modifier.fillMaxWidth().background(CocoTheme.colors.strip).padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
        HorizontalDivider(color = CocoTheme.colors.divider)
      }
      CompositionLocalProvider(LocalLastRow provides last) { itemContent(items[i]) }
    }
  }
}

/** A few rows in one block, on a page that isn't a list itself (the last doses of a pill). */
@Composable
fun <T> RowBlock(items: List<T>, modifier: Modifier = Modifier, row: @Composable (T) -> Unit) = CocoCard(modifier) {
  items.forEachIndexed { i, item -> CompositionLocalProvider(LocalLastRow provides (i == items.lastIndex)) { row(item) } }
}

/** What a list says when there is nothing in it. */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
  Column(
    modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
  }
}

/** Everything is done and nothing is left to do: the only place the parrot has, asleep on its branch. */
@Composable
fun AllDone(text: String, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text("All done", style = MaterialTheme.typography.headlineMedium)
    Text(text, Modifier.padding(top = 8.dp, bottom = 28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    Image(painterResource(R.drawable.sleeping_parrot), null, Modifier.size(width = 220.dp, height = 180.dp))
  }
}

/** The next page is due once the last visible row is within [ahead] rows of the end (header and footer rows count). */
fun isNearEnd(lastVisibleIndex: Int, totalRows: Int, ahead: Int = 5): Boolean = lastVisibleIndex >= totalRows - ahead

@Composable
fun LoadingFooter(text: String? = null) {
  Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(if (text == null) 28.dp else 18.dp), strokeWidth = if (text == null) 3.dp else 2.dp)
    if (text != null) {
      Spacer(Modifier.width(10.dp))
      Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
fun CenteredProgress(modifier: Modifier = Modifier) {
  Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** A thin error line above a list (with an X when [onDismiss] is given). */
@Composable
fun ErrorBanner(text: String, onDismiss: (() -> Unit)? = null) {
  Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
      if (onDismiss != null) IconButton(onDismiss) { Icon(Icons.Outlined.Close, "Dismiss", Modifier.size(18.dp)) }
    }
  }
}
