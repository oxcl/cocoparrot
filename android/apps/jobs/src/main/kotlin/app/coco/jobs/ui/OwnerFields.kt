package app.coco.jobs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormScaffold
import app.coco.core.ui.ItemCard
import app.coco.core.ui.PaddedCard
import app.coco.jobs.data.Change
import app.coco.jobs.data.failure
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A field with what it holds, or what it is for while it is empty. */
@Composable
fun FieldCard(field: OwnerField, value: String, onOpen: () -> Unit) =
  ItemCard(
    title = field.label,
    onClick = onOpen,
    snippet = if (value.isBlank()) field.hint else preview(value, 600),
    // What the owner wrote reads as text; what is still empty stays quiet.
    snippetColor = MaterialTheme.colorScheme.run { if (value.isBlank()) onSurfaceVariant else onSurface },
  )

/** One of the lists that hold for every search. Only that one is sent, so nothing else is overwritten. */
@Composable
fun SearchListScreen(fieldId: String, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val search by control.search.collectAsStateWithLifecycle()
  val field = SEARCH_LISTS.first { it.id == fieldId }
  LaunchedEffect(search == null) { if (search == null) failure { control.refreshSearch() } }
  FormScaffold(field.label, onBack) {
    val now = search ?: return@FormScaffold Hint("Loading…")
    ListForm(field, now.list(fieldId), onBack, control::saveSearchLists)
  }
}

/** One of the settings that are text. */
@Composable
fun SettingFieldScreen(fieldId: String, onBack: () -> Unit) {
  val control = LocalServer.current.control
  val settings by control.settings.collectAsStateWithLifecycle()
  val field = SETTING_FIELDS.first { it.id == fieldId }
  LaunchedEffect(settings == null) { if (settings == null) failure { control.refreshSettings() } }
  FormScaffold(field.label, onBack) {
    val now = settings ?: return@FormScaffold Hint("Loading…")
    TextForm(field, now.text(fieldId), onBack, control::saveSettings)
  }
}

private fun only(field: OwnerField, value: JsonElement) = JsonObject(mapOf(field.id to value))

@Composable
private fun TextForm(field: OwnerField, now: String, onBack: () -> Unit, save: suspend (JsonObject) -> Change) {
  var text by rememberSaveable { mutableStateOf(now) }
  Hint(field.hint)
  PaddedCard { if (field.id == GUIDE_TEXT) LongText(text, { text = it }, field.label) else Line(text, { text = it }, field.label, keyboard = KeyboardType.Uri) }
  FormEnd("${field.label}: saved", onDone = onBack) { problem ->
    val clean = if (field.id == WEBSITE && text.isNotBlank()) webAddress(text) else text.trim()
    if (clean == null) {
      problem("That isn't a web address")
      null
    } else save(only(field, JsonPrimitive(clean)))
  }
}

@Composable
private fun ListForm(field: OwnerField, now: List<String>, onBack: () -> Unit, save: suspend (JsonObject) -> Change) {
  var items by rememberDraft(ListSerializer(String.serializer())) { now.ifEmpty { listOf("") } }
  Hint(field.hint)
  PaddedCard { ListEditor(items) { items = it } }
  FormEnd("${field.label}: saved", onDone = onBack) { save(only(field, JsonArray(cleanList(items).map(::JsonPrimitive)))) }
}

/** The list as it is sent: without empty rows and repeats. */
fun cleanList(items: List<String>): List<String> = items.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/** [items] with the row [at] changed to [text]; a line break in it (typed or pasted) starts a new row. */
fun withRow(items: List<String>, at: Int, text: String): List<String> = items.take(at) + text.split('\n') + items.drop(at + 1)

/** A list of short texts: a field per row, each with a button to take it out. */
@Composable
private fun ListEditor(items: List<String>, onChange: (List<String>) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  /** The row that was just added gets the keyboard. */
  var added by remember { mutableStateOf<Int?>(null) }
  items.forEachIndexed { i, text ->
    val focus = remember { FocusRequester() }
    LaunchedEffect(added) {
      if (added == i) {
        focus.requestFocus()
        added = null
      }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      CocoTextField(
        text,
        { typed ->
          val rows = withRow(items, i, typed)
          if (rows.size > items.size) added = i + rows.size - items.size
          onChange(rows)
        },
        Modifier.weight(1f).focusRequester(focus),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
      )
      IconButton(onClick = { onChange(items.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Outlined.Close, if (text.isBlank()) "Remove this row" else "Remove $text") }
    }
  }
  TextButton(modifier = Modifier.fillMaxWidth(), onClick = { added = items.size; onChange(items + "") }) {
    Icon(Icons.Outlined.Add, null)
    Text("Add another", Modifier.padding(start = 4.dp))
  }
}
