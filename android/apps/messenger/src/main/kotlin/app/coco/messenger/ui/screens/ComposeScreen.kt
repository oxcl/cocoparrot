package app.coco.messenger.ui.screens

import app.coco.messenger.data.PHONE
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ui.NewMessageForm
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.Line
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.addressKey
import kotlinx.coroutines.launch

private fun Line.label() = "$name · $deviceName" + if (online) "" else " (offline)"

/** New message from any line the user may send from, on this phone or another; without an account from this phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeScreen(
  initialAddress: String,
  initialBody: String,
  initialLine: Int,
  onBack: () -> Unit,
  onSent: (lineId: Int, addressKey: String, address: String) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val allLines by Cloud.lines.collectAsStateWithLifecycle()
  val lines = allLines.filter { it.perms.send }
  var to by rememberSaveable { mutableStateOf(initialAddress) }
  var body by rememberSaveable { mutableStateOf(initialBody) }
  var lineId by rememberSaveable { mutableStateOf(initialLine) }
  var busy by rememberSaveable { mutableStateOf(false) }
  var pickerOpen by rememberSaveable { mutableStateOf(false) }

  val pictures = rememberPickedPictures()
  // Pictures go out from this phone only.
  val ownSim = remember(lineId) { Cloud.isOwn(context, lineId) }
  val sending = if (ownSim) pictures.uris else emptyList()

  LaunchedEffect(registered) { if (registered) runCatching { Cloud.refreshLines(context) } }
  // Default: this phone's own first SIM, else any online line.
  LaunchedEffect(lines, registered) {
    if (!registered) lineId = PHONE
    else if (lines.none { it.id == lineId }) {
      lineId = lines.firstOrNull { SimLines.subIdFor(context, it.id) != null }?.id
        ?: lines.firstOrNull { it.online }?.id ?: lines.firstOrNull()?.id ?: -1
    }
  }
  val selected = lines.firstOrNull { it.id == lineId }

  NewMessageForm(
    onBack,
    buttons = {
      SecondaryButton(
        modifier = Modifier.weight(1f),
        enabled = !busy && to.isNotBlank() && body.isNotBlank() && sending.isEmpty(), // a draft is only text
        onClick = {
          scope.launch {
            runCatching { Cloud.saveDraft(context, lineId.takeIf { it >= 0 }, to.trim(), body) }
              .onSuccess { onBack() }
              .onFailure { Toast.makeText(context, "Couldn't save: ${it.message}", Toast.LENGTH_LONG).show() }
          }
        },
      ) { Text("Save draft") }
      PrimaryButton(
        modifier = Modifier.weight(1f),
        icon = Icons.AutoMirrored.Outlined.Send,
        enabled = !busy && (selected != null || !registered) && to.isNotBlank() && (body.isNotBlank() || sending.isNotEmpty()),
        onClick = {
          busy = true
          val address = to.trim()
          scope.launch {
            runCatching { Cloud.send(context, lineId, address, body.trim(), sending) }
              .onSuccess { onSent(lineId, addressKey(address), address) }
              .onFailure { Toast.makeText(context, "Couldn't send: ${it.message}", Toast.LENGTH_LONG).show() }
            busy = false
          }
        },
      ) { Text("Send") }
    },
  ) {
    val fields = @Composable {
      MessageFields(to, { to = it }, body, { body = it })
      if (sending.isNotEmpty()) PickedRow(pictures)
      if (ownSim) SecondaryButton(pictures.pick, icon = Icons.Outlined.AttachFile) { Text("Add pictures") }
    }
    if (!registered) return@NewMessageForm fields()
    if (lines.isEmpty()) {
      Text("You can't send from any line yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    ExposedDropdownMenuBox(expanded = pickerOpen, onExpandedChange = { pickerOpen = it }) {
      CocoTextField(
        value = selected?.label() ?: "",
        onValueChange = {},
        readOnly = true,
        label = { Text("From") },
        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(pickerOpen) },
        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
      )
      DropdownMenu(expanded = pickerOpen, onDismissRequest = { pickerOpen = false }) {
        lines.forEach { l ->
          DropdownMenuItem(text = { Text(l.label()) }, onClick = {
            lineId = l.id
            pickerOpen = false
          })
        }
      }
    }
    fields()
  }
}
