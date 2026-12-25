package app.coco.mail

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.NewMessageForm
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.RemovableChip
import app.coco.core.ui.SearchSuggestField
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adds the picked or shared files to [draft]: what it is with them, and what to say when one couldn't be added. */
suspend fun withFiles(ctx: Context, draft: Draft, uris: List<Uri>): Pair<Draft, String?> = withContext(Dispatchers.IO) {
    var d = draft
    var problem: String? = null
    for (uri in uris) {
        // Another app may only hand over its own files, never the ones this app keeps for itself.
        if (uri.scheme != "content" || uri.authority.orEmpty().startsWith(ctx.packageName)) { problem = "That file can't be attached."; continue }
        try {
            val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            val content = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException()
            val file = content.use { Mail.drafts.addFile(d, name, ctx.contentResolver.getType(uri) ?: "application/octet-stream", it) }
            if (file == null) problem = "$name is too big: a mail can carry 25 MB in total." else d = d.copy(files = d.files + file)
        } catch (e: Exception) {
            problem = "Couldn't read a file: ${e.message ?: "the app it is in doesn't let it go"}"
        }
    }
    d to problem
}

@Composable
fun ComposeScreen(vm: AppViewModel, start: Draft) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // What was written survives the screen, the app and the phone: it is in the box from the first change on.
    var draft by remember { mutableStateOf(vm.box.find(start.id) ?: start) }
    var copies by remember { mutableStateOf(draft.cc.isNotBlank() || draft.bcc.isNotBlank()) }
    var problem by remember { mutableStateOf(draft.error?.let { "This wasn't sent: $it" }) }
    var menu by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    fun edit(next: Draft) {
        if (next.content == draft.content) return
        draft = next
        vm.box.changed(next)
    }
    fun attach(uris: List<Uri>) = scope.launch {
        val (added, wrong) = withFiles(ctx, draft, uris)
        problem = wrong
        edit(draft.copy(files = added.files))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) attach(it) }
    val leave = { vm.leaveCompose(draft) }
    BackHandler { leave() }
    // An answer starts in its text, a new mail with who it is for.
    val first = remember { FocusRequester() }
    val answers = remember { draft.to.isNotBlank() }
    LaunchedEffect(Unit) {
        vm.loadPeople()
        if (draft.rev == 0 && draft.text.isBlank() || draft.inReplyTo != null) first.requestFocus()
    }

    val account = vm.accounts.firstOrNull { it.id == draft.account }
    val domain = account?.takeIf { it.provider == "domain" }?.email
    // An own domain sends from any address there, so it is asked for. An answer goes from the one the mail came to.
    var asksAddress by remember { mutableStateOf(start.from == null || start.inReplyTo == null) }
    val from = draft.from?.takeUnless { asksAddress && domain != null } ?: account?.senderName() ?: draft.from ?: "choose account"
    val people = listOf(draft.to, draft.cc, draft.bcc).flatMap(::splitAddresses)

    if (discarding) ConfirmDelete("Discard this mail?", "What you have written is deleted.", onDismiss = { discarding = false }, action = "Discard") { vm.discardDraft(draft) }
    NewMessageForm(
        onBack = leave,
        buttons = {
            SecondaryButton({ picker.launch(arrayOf("*/*")) }, Modifier.weight(1f), icon = Icons.Default.AttachFile) { Text("Attach") }
            PrimaryButton(
                {
                    problem = missing(draft, domain)
                    if (problem == null) vm.send(draft)
                },
                Modifier.weight(1f),
                enabled = draft.account != null && people.isNotEmpty(),
                icon = Icons.AutoMirrored.Filled.Send,
            ) { Text("Send") }
        },
    ) {
        problem?.let { SettingsNote(it, error = true) }
        if (vm.accountsLoaded && vm.accounts.isEmpty()) SettingsNote("Connect a mail account first.", error = true)
        Box {
            SecondaryButton({ menu = true }, Modifier.fillMaxWidth()) {
                Text("From: $from", Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(menu, { menu = false }) {
                // What was answered or forwarded came to this address, or in this thread; another account sends without either.
                start.from?.let { DropdownMenuItem(text = { Text(it) }, onClick = { edit(draft.copy(account = start.account, from = it, threadId = start.threadId)); asksAddress = start.inReplyTo == null; menu = false }) }
                vm.accounts.forEach { a ->
                    DropdownMenuItem(text = { Text(a.senderName()) }, onClick = { asksAddress = true; edit(draft.copy(account = a.id, from = null, threadId = start.threadId.takeIf { a.id == start.account })); menu = false })
                }
            }
        }
        if (domain != null && asksAddress) key(account.id) {
            OwnAddressField(vm, account, draft.from) { edit(draft.copy(from = it)) }
        }
        AddressField("To", draft.to, vm.people, if (answers) Modifier else Modifier.focusRequester(first)) { edit(draft.copy(to = it)) }
        if (copies) {
            AddressField("Cc", draft.cc, vm.people) { edit(draft.copy(cc = it)) }
            AddressField("Bcc", draft.bcc, vm.people) { edit(draft.copy(bcc = it)) }
        } else {
            TextButton({ copies = true }) { Text("Add Cc or Bcc") }
        }
        CocoTextField(draft.subject, { edit(draft.copy(subject = it)) }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        CocoTextField(draft.text, { edit(draft.copy(text = it)) }, label = { Text("Message") }, minLines = 8, modifier = Modifier.fillMaxWidth().then(if (answers) Modifier.focusRequester(first) else Modifier))
        if (draft.files.isNotEmpty()) ChipRow {
            draft.files.forEach { f -> RemovableChip(f.name, "Remove ${f.name}") { edit(draft.copy(files = draft.files - f)) } }
        }
        if (!draft.isBlank) TextButton({ discarding = true }) {
            Icon(Icons.Outlined.Delete, null)
            Spacer(Modifier.width(8.dp))
            Text("Discard")
        }
    }
}

/** How an account shows as the sender: an own domain is every address there. */
private fun Account.senderName() = if (provider == "domain") "an address @$email" else email

/** Which address at the own domain [account] the mail comes from: any can be typed, the ones in use are offered. */
@Composable
private fun OwnAddressField(vm: AppViewModel, account: Account, from: String?, onChange: (String?) -> Unit) {
    val domain = account.email
    var typed by remember { mutableStateOf(from?.removeSuffix("@$domain").orEmpty()) }
    var choosing by remember { mutableStateOf(false) }
    val inUse by remember { vm.ownAddresses(account.id) }.collectAsState(emptyList())
    fun set(text: String) {
        typed = text
        onChange(localPart(text, domain).ifEmpty { null }?.let { "$it@$domain" })
    }
    SearchSuggestField(
        typed, { choosing = true; set(it) },
        suggestions = if (choosing) inUse.filter { localPart(typed, domain) in localPart(it, domain) }.take(5) else emptyList(),
        onSelect = { choosing = false; set(localPart(it, domain)) },
        title = { it },
        label = "Address before @$domain",
        modifier = Modifier.onFocusChanged { choosing = it.hasFocus && typed.isEmpty() },
    )
}

/** Recipients: each one entered is a chip under the field, and what is typed suggests [people]. [value] is the whole To line. */
@Composable
private fun AddressField(label: String, value: String, people: List<Person>, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    // What isn't an address yet is still being typed.
    var entered by remember { mutableStateOf(splitAddresses(value).filter(::isRecipient)) }
    var typed by remember { mutableStateOf(splitAddresses(value).filterNot(::isRecipient).joinToString(" ")) }
    fun set(chips: List<String>, rest: String) {
        entered = chips
        typed = rest
        onChange((chips + rest.trim()).filter { it.isNotEmpty() }.joinToString(", "))
    }
    fun type(text: String) {
        val parts = splitAddresses(text)
        val ended = text.trimStart().let { it.endsWith(' ') || it.endsWith(',') || it.endsWith(';') || it.endsWith('\n') }
        val whole = if (ended) parts else parts.dropLast(1)
        if (whole.isNotEmpty() && whole.all(::isRecipient)) set((entered + whole).distinct(), if (ended) "" else parts.last())
        else set(entered, text)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchSuggestField(
            typed, ::type,
            suggestions = remember(typed, entered, people) { suggest(people, typed, entered.map(::emailOf)) },
            onSelect = { set(entered + it.written, "") },
            title = { it.name.ifBlank { it.address } },
            subtitle = { p -> p.address.takeIf { p.name.isNotBlank() } },
            label = label,
            modifier = modifier.onFocusChanged { if (!it.hasFocus && isRecipient(typed)) set((entered + typed.trim()).distinct(), "") },
        )
        if (entered.isNotEmpty()) ChipRow {
            entered.forEach { a ->
                val (name, address) = senderName(a) to emailOf(a)
                RemovableChip(if (name == address) name else "$name <$address>", "Remove $name") { set(entered - a, typed) }
            }
        }
    }
}
