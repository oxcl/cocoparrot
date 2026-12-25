package app.coco.mail

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.NewMessageForm
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote

/** The picked file, read whole to be sent along. */
private fun readAttachment(ctx: Context, uri: Uri): SendAttachment? {
    val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: "file"
    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    return SendAttachment(name, ctx.contentResolver.getType(uri) ?: "application/octet-stream", Base64.encodeToString(bytes, Base64.NO_WRAP))
}

@Composable
fun ComposeScreen(vm: AppViewModel, draft: Draft) {
    val ctx = LocalContext.current
    var account by remember { mutableStateOf(draft.account) }
    var to by remember { mutableStateOf(draft.to) }
    var cc by remember { mutableStateOf("") }
    var bcc by remember { mutableStateOf("") }
    var copies by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf(draft.subject) }
    var body by remember { mutableStateOf(draft.body) }
    var menu by remember { mutableStateOf(false) }
    val files = remember { mutableStateListOf<SendAttachment>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { readAttachment(ctx, it) }?.let { files.add(it) }
    }
    // What was answered or forwarded came to this address, or in this thread; another account sends without either.
    val own = account == draft.account
    val from = draft.from.takeIf { own } ?: vm.accounts.firstOrNull { it.id == account }?.email ?: "choose account"
    val email = KeyboardOptions(keyboardType = KeyboardType.Email)

    NewMessageForm(
        onBack = { vm.back() },
        buttons = {
            SecondaryButton({ picker.launch(arrayOf("*/*")) }, Modifier.weight(1f), icon = Icons.Default.AttachFile) { Text("Attach") }
            PrimaryButton(
                { account?.let { a -> vm.send(SendRequest(a, to, cc, bcc, subject, body, draft.inReplyTo, draft.threadId.takeIf { own }, files.toList(), draft.from.takeIf { own })) {} } },
                Modifier.weight(1f),
                enabled = !vm.busy && account != null && to.isNotBlank(),
                icon = Icons.AutoMirrored.Filled.Send,
            ) { Text("Send") }
        },
    ) {
        vm.error?.let { SettingsNote(it, error = true) }
        if (vm.accountsLoaded && vm.sendable.isEmpty() && draft.from == null) SettingsNote("None of your accounts can send mail.", error = true)
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box {
            SecondaryButton({ menu = true }, Modifier.fillMaxWidth()) {
                Text("From: $from", Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(menu, { menu = false }) {
                draft.from?.let { DropdownMenuItem(text = { Text(it) }, onClick = { account = draft.account; menu = false }) }
                vm.sendable.forEach { a -> DropdownMenuItem(text = { Text(a.email) }, onClick = { account = a.id; menu = false }) }
            }
        }
        CocoTextField(to, { to = it }, label = { Text("To") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = email)
        if (copies) {
            CocoTextField(cc, { cc = it }, label = { Text("Cc") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = email)
            CocoTextField(bcc, { bcc = it }, label = { Text("Bcc") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = email)
        } else {
            TextButton({ copies = true }) { Text("Add Cc or Bcc") }
        }
        CocoTextField(subject, { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        CocoTextField(body, { body = it }, label = { Text("Message") }, minLines = 8, modifier = Modifier.fillMaxWidth())
        if (files.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            files.forEachIndexed { i, f ->
                InputChip(
                    selected = false,
                    onClick = { files.removeAt(i) },
                    label = { Text(f.filename, color = MaterialTheme.colorScheme.onSurface) },
                    trailingIcon = { Icon(Icons.Outlined.Close, "Remove ${f.filename}", Modifier.size(18.dp)) },
                )
            }
        }
    }
}
