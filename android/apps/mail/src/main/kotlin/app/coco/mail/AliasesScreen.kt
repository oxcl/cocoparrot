package app.coco.mail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.calendar.Calendar
import app.coco.core.common.CocoTime
import app.coco.core.ui.CenteredProgress
import app.coco.core.ui.CocoCard
import app.coco.core.ui.CocoFab
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.EmptyState
import app.coco.core.ui.ErrorBanner
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.rememberCopy
import kotlinx.coroutines.launch

/** What is known about an alias in one line: its mail, the last one, its tier, and whether it is off. */
fun aliasLine(al: Alias, tierName: String?, calendar: Calendar): String = listOfNotNull(
    if (al.count == 1) "1 mail" else "${al.count} mails",
    al.last_at?.let { "last ${CocoTime.short(it, calendar = calendar)}" },
    al.unread?.takeIf { it > 0 }?.let { "$it unread" },
    tierName ?: "domain default",
    if (al.enabled) null else "disabled",
).joinToString(" · ")

@Composable
fun AliasesScreen(vm: AppViewModel, account: Account) {
    val scope = rememberCoroutineScope()
    val copy = rememberCopy()
    var data by remember { mutableStateOf<AliasList?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Alias?>(null) }
    var creating by remember { mutableStateOf(false) }
    val calendar by Mail.settings.calendar.collectAsStateWithLifecycle()
    fun load() { scope.launch { try { data = vm.api.aliases(account.id) } catch (e: Exception) { err = e.message } } }
    LaunchedEffect(account.id) { load() }
    fun run(block: suspend () -> Unit) { scope.launch { try { err = null; block(); load() } catch (e: Exception) { err = e.message } } }

    if (creating || editing != null) {
        val a = editing
        var local by remember { mutableStateOf("") }
        var tier by remember { mutableStateOf(a?.tier.orEmpty()) }
        var note by remember { mutableStateOf(a?.note.orEmpty()) }
        AlertDialog(
            onDismissRequest = { creating = false; editing = null },
            title = { Text(if (a == null) "New alias" else a.address) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (a == null) CocoTextField(local, { local = it.trim() }, label = { Text("Name before @${data?.domain ?: account.email}") }, singleLine = true)
                    TierPicker(vm, tier, { tier = it })
                    CocoTextField(note, { note = it }, label = { Text("Note (what is this address for?)") })
                }
            },
            confirmButton = {
                TextButton(enabled = a != null || local.isNotEmpty(), onClick = {
                    creating = false; editing = null
                    if (a == null) run { vm.api.createAlias(account.id, local, tier.ifEmpty { null }, note) }
                    else run { vm.api.patchAlias(account.id, a.address, tier = tier, note = note) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ creating = false; editing = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = { CocoTopBar("Aliases", onBack = { vm.back() }, subtitle = account.email) },
        floatingActionButton = { CocoFab(Icons.Default.Add, "New alias") { creating = true } },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            err?.let { e -> ErrorBanner(e) { err = null } }
            val d = data
            if (d == null) {
                if (err == null) CenteredProgress()
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Column(Modifier.padding(8.dp)) { SettingsNote(if (d.catchAll) "Catch-all is on: any address you receive mail at becomes an alias." else "Catch-all is off: only the aliases below receive mail.") } }
                    if (d.aliases.isEmpty()) item { EmptyState("No aliases yet.") }
                    items(d.aliases, key = { it.address }) { al ->
                        CocoCard(onClick = { editing = al }, onLongClick = { copy(al.address) }) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(al.address, fontWeight = if ((al.unread ?: 0) > 0) FontWeight.Bold else FontWeight.Medium,
                                        color = if (al.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                                    val tierName = al.tier?.let { id -> vm.sidebar.tiers.firstOrNull { it.id == id }?.name ?: id }
                                    SettingsNote(aliasLine(al, tierName, calendar))
                                    if (!al.note.isNullOrBlank()) Text(al.note, style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(al.enabled, { on -> run { vm.api.patchAlias(account.id, al.address, enabled = on) } }, Modifier.semantics { contentDescription = "Receive mail at ${al.address}" })
                            }
                        }
                    }
                }
            }
        }
    }
}
