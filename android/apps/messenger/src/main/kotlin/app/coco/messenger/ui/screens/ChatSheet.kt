package app.coco.messenger.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.MusicOff
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.common.CocoTime
import app.coco.core.ui.AccentPicker
import app.coco.core.ui.Accents
import app.coco.core.ui.Looks
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SendLaterSheet
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SheetRow
import app.coco.messenger.CocoApp
import app.coco.messenger.MessengerBrand
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.SimLine
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.canAnswer
import app.coco.messenger.data.ChatLook
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.Reminder
import app.coco.messenger.notify.MessengerItems
import app.coco.messenger.sms.Reminders
import app.coco.messenger.sms.Scheduled
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** What a [ChatSheet] opens on. */
enum class ChatPage { All, Mute, Color, Background, Sim }

/** "SIM 1 · Beeline", as the phone's own settings name it. */
fun SimLine.title() = listOfNotNull("SIM ${(slot ?: 0) + 1}", carrier).joinToString(" · ")

/** A sheet from the bottom with a [title] over what is in it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
  ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
      Text(title, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
      content()
    }
  }

/** How this one chat looks and sounds: its colour, background, sound, SIM card, and muting or blocking it. */
@Composable
fun ChatSheet(lineId: Int, key: String, address: String, title: String, first: ChatPage, onClose: () -> Unit, onBlocked: () -> Unit) {
  val context = LocalContext.current
  val scope = (context.applicationContext as CocoApp).scope
  val looks by Cloud.looks.collectAsStateWithLifecycle()
  val look = looks[key] ?: ChatLook()
  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  val blocked by Cloud.blocked.collectAsStateWithLifecycle()
  var page by rememberSaveable { mutableStateOf(first) }
  var returned by remember { mutableIntStateOf(0) } // from Android's page of the sound
  LifecycleResumeEffect(Unit) {
    returned++
    onPauseOrDispose {}
  }
  val sims = remember { if (lineId == PHONE) SimLines.discover(context) else emptyList() }
  fun set(change: (ChatLook) -> ChatLook) = scope.launch { Cloud.setLook(context, key, change) }
  val muted = look.mutedUntil?.takeIf { look.isMuted() }

  when (page) {
    ChatPage.All -> BottomSheet(title, onClose) {
      SheetRow(if (muted != null) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications, "Mute", muted?.let { mutedText(it) } ?: "Off") { page = ChatPage.Mute }
      val own = remember(returned) { MessengerItems.ownChannel(context, key) != null }
      SheetRow(Icons.Outlined.MusicNote, "Sound and vibration", if (own) "Its own" else "Usual") { MessengerItems.chooseSound(context, key, title) }
      if (own) SheetRow(Icons.Outlined.MusicOff, "Use the usual sound") { MessengerItems.usualSound(context, key); returned++ }
      SheetRow(Icons.Outlined.Palette, "Colour", look.color?.replaceFirstChar(Char::uppercase) ?: "Usual") { page = ChatPage.Color }
      SheetRow(Icons.Outlined.Wallpaper, "Background", look.background?.let { b -> Backgrounds.drawn.firstOrNull { it.first == b }?.second ?: "Your picture" } ?: "Usual") { page = ChatPage.Background }
      if (sims.size > 1 && canAnswer(address)) SheetRow(Icons.Outlined.SimCard, "SIM card", sims.firstOrNull { it.subId == look.sim }?.title() ?: "Automatic") { page = ChatPage.Sim }
      if (blocked.any { !it.word && it.key == key }) SheetRow(Icons.Outlined.Block, "Unblock") {
        onClose()
        scope.launch { Cloud.setSpam(context, lineId, key, false) }
      }
      else SheetRow(Icons.Outlined.Block, "Block", danger = true) {
        onClose()
        scope.launch { Cloud.block(context, lineId, key, address) }
        Toast.makeText(context, "$title is blocked. What they write goes to Spam.", Toast.LENGTH_LONG).show()
        onBlocked()
      }
    }
    ChatPage.Mute -> BottomSheet("Mute $title", onClose) {
      fun until(at: Long?) {
        set { it.copy(mutedUntil = at) }
        onClose()
      }
      if (muted != null) SheetRow(Icons.Outlined.Notifications, "Unmute", mutedText(muted)) { until(null) }
      val hour = 3600_000L
      listOf("For 1 hour" to hour, "For 8 hours" to 8 * hour).forEach { (name, long) -> SheetRow(Icons.Outlined.Schedule, name) { until(System.currentTimeMillis() + long) } }
      SheetRow(Icons.Outlined.Schedule, "Until tomorrow morning") { until(LocalDate.now().plusDays(1).atTime(8, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()) }
      SheetRow(Icons.Outlined.Schedule, "For a week") { until(System.currentTimeMillis() + 7 * 24 * hour) }
      SheetRow(Icons.Outlined.NotificationsOff, "Always") { until(ChatLook.ALWAYS) }
    }
    ChatPage.Color -> BottomSheet("Colour of $title", onClose) {
      val app = Looks.current.collectAsStateWithLifecycle().value.accent
      AccentPicker(look.color, Accents.choices[app] ?: MessengerBrand.accent, "Usual", { c -> set { it.copy(color = c) } }, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
      SettingsNote("For their name in the list, and for what you write to them.", modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
    ChatPage.Background -> BottomSheet("Background", onClose) {
      BackgroundPicker(look.background, { b -> set { it.copy(background = b) } }, usual = prefs.background, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
    ChatPage.Sim -> BottomSheet("Answer from", onClose) {
      SimRow("The SIM card they wrote to", null, look.sim == null || sims.none { it.subId == look.sim }) { set { it.copy(sim = null) }; onClose() }
      sims.forEach { sim -> SimRow(sim.title(), sim.number, sim.subId == look.sim) { set { it.copy(sim = sim.subId) }; onClose() } }
    }
  }
}

@Composable
private fun mutedText(until: Long) = if (until == ChatLook.ALWAYS) "Always" else "Until ${CocoTime.short(LocalContext.current, until)}"

/** A SIM card to choose, ticked when it is [chosen]. */
@Composable
fun SimRow(name: String, number: String?, chosen: Boolean, onClick: () -> Unit) =
  SheetRow(if (chosen) Icons.Outlined.Check else Icons.Outlined.SimCard, name, number, onClick = onClick)

/** When to be told of a message again. [existing]: the reminder it has. */
@Composable
fun RemindSheet(r: Reminder, existing: Reminder?, onClose: () -> Unit) {
  val context = LocalContext.current
  val scope = (context.applicationContext as CocoApp).scope
  SendLaterSheet(
    onPick = { at ->
      onClose()
      scope.launch { Reminders.add(context, r.copy(at = at)) }
      Toast.makeText(context, "Reminder set: ${CocoTime.full(context, at)}", Toast.LENGTH_LONG).show()
    },
    onDismiss = onClose, title = "Remind me",
    note = {
      if (existing != null) SheetRow(Icons.Outlined.Delete, "Remove the reminder", CocoTime.short(context, existing.at), danger = true) {
        onClose()
        scope.launch { Reminders.remove(context, existing) }
      }
      ExactTimes("It may come some minutes late, unless you allow exact alarms.")
    },
  )
}

/** The way to Android's setting for alarms to the minute, while it is off; [late] says what that means here. */
@Composable
fun ExactTimes(late: String) {
  val context = LocalContext.current
  var exact by remember { mutableStateOf(Scheduled.canBeExact(context)) }
  LifecycleResumeEffect(Unit) {
    exact = Scheduled.canBeExact(context)
    onPauseOrDispose {}
  }
  if (!exact) Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SettingsNote(late)
    SecondaryButton({ Scheduled.askToBeExact(context) }) { Text("Allow exact times") }
  }
}
