package app.coco.messenger.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.coco.core.common.CocoTime
import app.coco.core.items.FilterContact
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoTextField
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.contactSuggestions
import app.coco.messenger.data.contactName

/** "14:05" today, "Dec 16" this year, "Dec 16, 2025" before that (core:common CocoTime). */
fun formatTime(context: Context, millis: Long): String = CocoTime.short(context, millis)

/** Who a new message goes to (a number, or a contact found by name), and its text. */
@Composable
fun MessageFields(to: String, onTo: (String) -> Unit, body: String, onBody: (String) -> Unit) {
  val context = LocalContext.current
  val name = contactName(to.trim())
  var found by remember { mutableStateOf(emptyList<FilterContact>()) }
  var chosen by rememberSaveable { mutableStateOf(to) }
  LaunchedEffect(to) {
    found = if (to.isBlank() || to == chosen) emptyList()
    else contactSuggestions(context.applicationContext, to.trim()).filter { canReceive(it.value) && it.value != to.trim() }.take(5)
  }
  CocoTextField(
    value = to,
    onValueChange = onTo,
    label = { Text("To (name or number)") },
    supportingText = if (name == to.trim()) null else ({ Text(name) }),
    singleLine = true,
    modifier = Modifier.fillMaxWidth(),
  )
  found.forEach { c ->
    CocoListRow(
      title = c.name,
      time = "",
      onClick = { chosen = c.value; onTo(c.value) },
      snippet = c.value.takeIf { it != c.name },
      wrap = true,
    )
  }
  CocoTextField(value = body, onValueChange = onBody, label = { Text("Message") }, minLines = 5, modifier = Modifier.fillMaxWidth())
}
