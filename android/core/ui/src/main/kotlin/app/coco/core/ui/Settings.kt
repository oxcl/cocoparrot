package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * A screen with a back arrow (none without [onBack]: a tab) and a scrolling column: settings and every simple form.
 * [bottomBar] is for its [ActionBar], [snackbarHost] for its messages.
 */
@Composable
fun FormScaffold(
  title: String,
  onBack: (() -> Unit)?,
  bottomBar: @Composable () -> Unit = {},
  snackbarHost: @Composable () -> Unit = {},
  content: @Composable ColumnScope.() -> Unit,
) {
  CocoScaffold(
    topBar = { CocoTopBar(title, onBack) },
    bottomBar = bottomBar,
    snackbarHost = snackbarHost,
  ) { padding ->
    Column(
      Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + LocalBarSpace.current),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
  }
}

/** Settings: sections stacked in a [FormScaffold]. */
@Composable
fun SettingsScaffold(onBack: (() -> Unit)?, title: String = "Settings", snackbarHost: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
  FormScaffold(title, onBack, snackbarHost = snackbarHost, content = content)

/** A titled group of settings: the title on the page, its settings on a white card. */
@Composable
fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 4.dp))
    PaddedCard(content = content)
  }
}

/** A [SettingsSection] that opens a page: what is set, and the way to change it. */
@Composable
fun SettingsLink(title: String, onOpen: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 4.dp))
    PaddedCard(onClick = onOpen) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), content = content)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

/** A quiet line of explanation or status, in a section or a form. */
@Composable
fun SettingsNote(text: String, error: Boolean = false, color: Color? = null, modifier: Modifier = Modifier) {
  Text(
    text,
    modifier = modifier,
    style = MaterialTheme.typography.bodySmall,
    color = color ?: if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
  )
}
