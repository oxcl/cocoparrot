package app.coco.messenger.ui.screens

import android.provider.Telephony
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.coco.core.ui.NewMessageForm
import app.coco.core.ui.PrimaryButton
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.sms.SmsSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun NewMessageScreen(initialAddress: String, initialBody: String, onBack: () -> Unit, onSent: (threadId: Long, address: String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var to by rememberSaveable { mutableStateOf(initialAddress) }
  var body by rememberSaveable { mutableStateOf(initialBody) }
  var sending by rememberSaveable { mutableStateOf(false) }

  NewMessageForm(
    onBack,
    buttons = {
      PrimaryButton(
        modifier = Modifier.fillMaxWidth(),
        icon = Icons.AutoMirrored.Outlined.Send,
        enabled = !sending && to.isNotBlank() && body.isNotBlank(),
        onClick = {
          sending = true
          val address = to.trim()
          val text = body.trim()
          scope.launch {
            val result = withContext(Dispatchers.IO) {
              runCatching {
                require(canReceive(address)) { "$address isn't a phone number" }
                SmsSender.send(context, address, text)
                Telephony.Threads.getOrCreateThreadId(context, address)
              }
            }
            sending = false
            result.onSuccess { onSent(it, address) }
              .onFailure { Toast.makeText(context, "Couldn't send: ${it.message}", Toast.LENGTH_LONG).show() }
          }
        },
      ) { Text("Send") }
    },
  ) { MessageFields(to, { to = it }, body, { body = it }) }
}
