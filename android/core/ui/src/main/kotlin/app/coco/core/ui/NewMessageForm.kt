package app.coco.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The form of a new message: its fields scroll, [buttons] stay at the bottom, above the keyboard. */
@Composable
fun NewMessageForm(onBack: () -> Unit, buttons: @Composable RowScope.() -> Unit, fields: @Composable ColumnScope.() -> Unit) {
  Scaffold(topBar = { CocoTopBar("New message", onBack) }) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
      Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = fields,
      )
      Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), content = buttons)
    }
  }
}
