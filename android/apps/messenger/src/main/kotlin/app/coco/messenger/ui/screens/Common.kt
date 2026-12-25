package app.coco.messenger.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import app.coco.core.common.CocoTime
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.PromptScreen
import app.coco.core.ui.SecondaryButton

/** "14:05" today, "Dec 16" this year, "Dec 16, 2025" before that (core:common CocoTime). */
fun formatTime(context: Context, millis: Long): String = CocoTime.short(context, millis)

/** Shown until the user makes Coco the default SMS app (required to receive and store SMS). */
@Composable
fun DefaultSmsScreen(onMakeDefault: () -> Unit) =
  PromptScreen("Make Coco your SMS app", "To receive and send texts, Coco needs to be your default SMS app.") {
    PrimaryButton(onClick = onMakeDefault, modifier = Modifier.fillMaxWidth()) { Text("Set as default SMS app") }
  }

/** Shown when the phone hasn't granted SMS permissions (Xiaomi and some others don't grant them with the role). */
@Composable
fun SmsPermissionScreen(askedBefore: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) =
  PromptScreen("Allow SMS access", "Coco needs permission to read, receive and send SMS. Your phone didn't grant it automatically.") {
    PrimaryButton(onClick = onRequest, modifier = Modifier.fillMaxWidth()) { Text("Allow SMS access") }
    if (askedBefore) {
      Text(
        "If nothing happened: open the app settings → Permissions → SMS → Allow. " +
          "On Xiaomi, also check \"Other permissions\" for SMS-related switches.",
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      SecondaryButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("Open app settings") }
    }
  }

/** Who a new message goes to, and its text. */
@Composable
fun MessageFields(to: String, onTo: (String) -> Unit, body: String, onBody: (String) -> Unit) {
  CocoTextField(
    value = to,
    onValueChange = onTo,
    label = { Text("To (phone number)") },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
    modifier = Modifier.fillMaxWidth(),
  )
  CocoTextField(value = body, onValueChange = onBody, label = { Text("Message") }, minLines = 5, modifier = Modifier.fillMaxWidth())
}
