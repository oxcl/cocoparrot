package app.coco.dictation.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsScaffold
import app.coco.core.ui.SettingsSection
import app.coco.core.update.AboutSection
import app.coco.dictation.BuildConfig
import app.coco.dictation.DictationBrand
import app.coco.dictation.engine.Languages
import app.coco.dictation.engine.LanguagesState
import app.coco.dictation.engine.PACKS
import app.coco.dictation.engine.Pack
import app.coco.dictation.engine.codeName

/** The whole app: try it, the languages that are here, and all there are. */
@Composable
fun HomeScreen(languages: Languages) = SettingsScaffold(onBack = null, title = DictationBrand.appName) {
  val state by languages.state.collectAsStateWithLifecycle()
  var deleting by remember { mutableStateOf<Pack?>(null) }
  val here = PACKS.filter { it.id in state.installed }

  if (here.isEmpty()) SettingsNote("Get a language, and you can speak in every Coco app: touch the microphone in a message, a note or a search. Your server writes it down when there is a connection, this app when there is none.")
  else {
    SettingsSection("Try it") {
      var text by rememberSaveable { mutableStateOf("") }
      CocoTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Touch the microphone and speak") }, minLines = 3)
      if (text.isNotEmpty()) SecondaryButton({ text = "" }) { Text("Clear") }
    }
    SettingsSection("Your languages") {
      here.forEachIndexed { i, pack ->
        if (i > 0) HorizontalDivider(color = CocoTheme.colors.divider)
        Mine(pack, state, choice = here.size > 1, onUse = { languages.use(pack) }, onCodes = { languages.listenFor(pack, it) }, onDelete = { deleting = pack })
      }
    }
  }
  Others(state, languages)
  AboutSection(DictationBrand.appName, BuildConfig.VERSION_NAME) {
    SettingsNote("The languages are TinyASR, made by Telegram and free software (GPL 3). They come from Hugging Face.")
  }
  deleting?.let { pack ->
    ConfirmDelete("Delete ${pack.name}?", "You can get it again at any time.", onDismiss = { deleting = null }) { languages.delete(pack) }
  }
}

/** A pack that is here. The one that listens shows what it listens for, where that is a choice. */
@Composable
private fun Mine(pack: Pack, state: LanguagesState, choice: Boolean, onUse: () -> Unit, onCodes: (List<String>) -> Unit, onDelete: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  val used = state.used == pack.id
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(
      Modifier.weight(1f).then(if (choice) Modifier.selectable(used, role = Role.RadioButton, onClick = onUse) else Modifier).padding(vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (choice) RadioButton(used, onClick = null)
      Column {
        Text(pack.name)
        Text(megabytes(state.installed[pack.id] ?: 0) + if (used && choice) ", listens now" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    IconButton(onDelete) { Icon(Icons.Outlined.DeleteOutline, "Delete ${pack.name}") }
  }
  if (used && pack.codes.size > 1) {
    Text("Listens for", style = MaterialTheme.typography.labelLarge)
    ChipRow {
      pack.codes.forEach { code ->
        val on = code in state.codes
        ChoiceChip(codeName(code), on, { onCodes(if (on) state.codes - code else pack.codes.filter { it in state.codes || it == code }) }, many = true)
      }
    }
    SettingsNote("Fewer languages, fewer mistakes: turn off those you don't speak.")
  }
}

/** All that can be got, the phone's own languages first. */
@Composable
private fun Others(state: LanguagesState, languages: Languages) = SettingsSection("Get a language") {
  var query by rememberSaveable { mutableStateOf("") }
  val locales = LocalConfiguration.current.locales
  val sorted = remember(locales) {
    val own = List(locales.size()) { locales[it].language }
    PACKS.sortedWith(compareByDescending<Pack> { p -> p.languages.count { it in own } }.thenBy { it.name })
  }
  CocoTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search languages") }, singleLine = true, trailingIcon = { Icon(Icons.Outlined.Search, null) })
  val found = sorted.filter { p -> p.id !in state.installed && (query.isBlank() || p.codes.any { codeName(it).contains(query.trim(), ignoreCase = true) }) }
  if (found.isEmpty()) SettingsNote(if (query.isBlank()) "You have them all." else "No other language matches “${query.trim()}”.")
  found.forEachIndexed { i, pack ->
    if (i > 0) HorizontalDivider(color = CocoTheme.colors.divider)
    Offer(pack, state.loading[pack.id], state.failed[pack.id], onGet = { languages.get(pack) }, onStop = { languages.stop(pack) })
  }
}

@Composable
private fun Offer(pack: Pack, loading: Float?, failed: String?, onGet: () -> Unit, onStop: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f)) {
      Text(pack.name)
      Text(if (loading == null) megabytes(pack.file.bytes) else "${(loading * 100).toInt()} % of ${megabytes(pack.file.bytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (loading == null) SecondaryButton(onGet, compact = true) { Text("Get") } else IconButton(onStop) { Icon(Icons.Outlined.Close, "Stop the download") }
  }
  if (loading != null) LinearProgressIndicator({ loading }, Modifier.fillMaxWidth())
  if (failed != null) SettingsNote(failed, error = true)
}

private fun megabytes(bytes: Long) = "${(bytes + 500_000) / 1_000_000} MB"
