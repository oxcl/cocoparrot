package app.coco.messenger.ui.screens

import android.content.Intent
import android.provider.Settings as PhoneSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.ai.TranslationSettingsSection
import app.coco.core.auth.CocoAuth
import app.coco.core.cloud.AiChoice
import app.coco.core.cloud.CloudRow
import app.coco.core.cloud.CloudSync as SharedCloud
import app.coco.core.items.TextFold
import app.coco.core.onboarding.rememberAccess
import app.coco.core.onboarding.rememberFeature
import app.coco.core.ui.AccentPicker
import app.coco.core.ui.AppLock
import app.coco.core.ui.ChipChoice
import app.coco.core.ui.ChipRow
import app.coco.core.ui.CocoTextField
import app.coco.core.ui.FormDialog
import app.coco.core.ui.GroupedSettings
import app.coco.core.ui.Looks
import app.coco.core.ui.RemovableChip
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.Setting
import app.coco.core.ui.SettingTitle
import app.coco.core.ui.SettingsGroup
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SwitchRow
import app.coco.core.ui.ThemeChoice
import app.coco.core.ui.isDark
import app.coco.core.update.AboutSection
import app.coco.messenger.BuildConfig
import app.coco.messenger.MessengerBrand
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.CloudConfig
import app.coco.messenger.cloud.CloudSync
import app.coco.messenger.cloud.SimLine
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.data.Blocked
import app.coco.messenger.data.BubbleShape
import app.coco.messenger.data.PhoneState
import app.coco.messenger.data.Prefs
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.SwipeTo
import app.coco.messenger.data.contactName
import app.coco.messenger.ui.FilteringSpam
import app.coco.messenger.ui.ForSims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The ids of the groups that something opens directly. */
object SettingsGroups {
  const val TRANSLATION = "translation"
}

/** Messenger's settings, in groups with a search over them (core:ui GroupedSettings), and the row that opens the page of the account. */
@Composable
fun SettingsScreen(group: String?, onBack: () -> Unit, onAccount: () -> Unit, onSetUp: () -> Unit) {
  val context = LocalContext.current
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  var sims by remember { mutableStateOf(SimLines.discover(context)) }
  val showSims = rememberAccess(ForSims) { sims = SimLines.discover(context); CloudSync.registerLines(context) }
  val severalSims = sims.size > 1 || sims.isEmpty() && SimLines.slots(context) > 1

  val groups = listOfNotNull(
    SettingsGroup("look", "Look", "Theme, colours, text size, background", Icons.Outlined.Palette, look(prefs)),
    SettingsGroup("chats", "Chats", "Swiping, sending, " + if (severalSims) "SIM cards" else "undo", Icons.AutoMirrored.Outlined.Chat, chats(prefs) + if (severalSims) simCards(prefs, sims, registered, showSims) else emptyList()),
    SettingsGroup("notifications", "Notifications", "Sound, login codes", Icons.Outlined.Notifications, notifications(prefs)),
    SettingsGroup("privacy", "Privacy and spam", "App lock, blocking, spam filter", Icons.Outlined.Lock, listOf(
      Setting("App lock", "fingerprint face password security biometric") { LockSwitch() },
      Setting("Blocked numbers", "block sender contact") { BlockedList(word = false) },
      Setting("Blocked words", "block text spam") { BlockedList(word = true) },
      Setting("Spam filter", "ai scam advertising junk") { SpamSwitch(registered, onSetUp) },
    )),
    if (registered) SettingsGroup(SettingsGroups.TRANSLATION, "Translation", "Languages, what is always translated", Icons.Outlined.Translate, listOf(
      Setting("Translation", "language translate always never", own = true) { TranslationSettingsSection(Cloud.translation) },
    )) else null,
    if (registered) SettingsGroup("phone", "This phone", "Its SIM cards, last upload", Icons.Outlined.SimCard, listOf(Setting("This phone", "sync upload lines sim") { ThisPhone(showSims) })) else null,
  )
  GroupedSettings(groups, onBack, open = group) {
    CloudRow(CocoAuth.account, onOpen = onAccount)
    AboutSection(MessengerBrand.appName, BuildConfig.VERSION_NAME)
  }
}

private fun look(prefs: Prefs) = listOf(
  Setting("Preview", own = true, found = false) { Preview(prefs) },
  Setting("Theme", "dark light black night mode amoled") {
    val context = LocalContext.current
    val look by Looks.current.collectAsStateWithLifecycle()
    SettingTitle("Theme")
    ChipChoice(null, ThemeChoice.entries.map { it.name to it.label }, look.theme.name) { id -> Looks.change(context) { it.copy(theme = ThemeChoice.valueOf(id)) } }
    if (look.theme == ThemeChoice.Dark || look.theme == ThemeChoice.Phone && isDark(look) || look.black) {
      SwitchRow("Pure black", look.black, { on -> Looks.change(context) { it.copy(black = on) } }, note = "In the dark theme")
    }
  },
  Setting("App colour", "color accent") {
    val context = LocalContext.current
    val look by Looks.current.collectAsStateWithLifecycle()
    SettingTitle("App colour")
    AccentPicker(look.accent, MessengerBrand.accent, "Red", { id -> Looks.change(context) { it.copy(accent = id) } })
  },
  Setting("Text size in chats", "font big small zoom pinch") {
    SettingTitle("Text size in chats", "Or put two fingers on a chat and spread them")
    Slider(prefs.textSize, PrefsStore::showTextSize, valueRange = PrefsStore.TEXT_SIZES, onValueChangeFinished = { PrefsStore.change { it } })
  },
  Setting("Chat background", "wallpaper picture photo image") {
    SettingTitle("Chat background", "One chat can have its own: tap its name at the top")
    BackgroundPicker(prefs.background, { b -> PrefsStore.change { it.copy(background = b.orEmpty()) } })
  },
  Setting("Message shape", "bubble corners round square") {
    SettingTitle("Message shape")
    ChipChoice(null, BubbleShape.entries.map { it.name to it.label }, prefs.bubbles.name) { id -> PrefsStore.change { it.copy(bubbles = BubbleShape.valueOf(id)) } }
  },
  Setting("Shamsi calendar", "jalali persian iranian solar date") {
    SwitchRow("Shamsi calendar", prefs.shamsi, { on -> PrefsStore.change { it.copy(shamsi = on) } }, note = "Beside the usual one, where you choose a date")
  },
  Setting("List of chats", "compact roomy dense density rows") {
    SettingTitle("List of chats")
    ChipChoice(null, listOf("roomy" to "Roomy", "compact" to "Compact"), if (prefs.tightList) "compact" else "roomy") { id -> PrefsStore.change { it.copy(tightList = id == "compact") } }
  },
)

/** A small chat that shows what the settings under it do. */
@Composable
private fun Preview(prefs: Prefs) = OnBackground(prefs.background, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)) {
  Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Bubble("Is it the place by the river?", 0, fromMe = false, time = "4:55 PM", links = false)
    Bubble("That's the one 🌊", 0, fromMe = true, time = "4:57 PM", state = "delivered", links = false)
  }
}

private fun chats(prefs: Prefs) = listOf(
  Setting("Swipe a chat to the left", "swiping archive delete read gesture") {
    SettingTitle("Swipe a chat to the left", if (prefs.swipe == SwipeTo.Nothing) "Swiping moves between the tabs" else "In the list. Swiping to the right still moves between the tabs")
    ChipChoice(null, SwipeTo.entries.map { it.name to it.label }, prefs.swipe.name) { id -> PrefsStore.change { it.copy(swipe = SwipeTo.valueOf(id)) } }
  },
  Setting("Enter key", "send new line keyboard return") {
    SettingTitle("Enter key")
    ChipChoice(null, listOf("line" to "New line", "send" to "Sends"), if (prefs.enterSends) "send" else "line") { id -> PrefsStore.change { it.copy(enterSends = id == "send") } }
  },
  Setting("Undo after sending", "take back delay seconds cancel unsend") {
    SettingTitle("Undo after sending", "A message waits this long before it goes out")
    ChipChoice(null, PrefsStore.UNDO_SECONDS.map { "$it" to if (it == 0) "Off" else "$it sec" }, "${prefs.undoSeconds}") { id -> PrefsStore.change { it.copy(undoSeconds = id.toInt()) } }
  },
)

/** Only on a phone with room for more than one. On a server's lines each conversation has its SIM card, so there is none to choose for answers. */
private fun simCards(prefs: Prefs, sims: List<SimLine>, registered: Boolean, onShow: () -> Unit): List<Setting> {
  if (sims.isEmpty()) return listOf(Setting("SIM cards", "dual sim line number") {
    SettingTitle("SIM cards", "To choose which one a message goes from")
    SecondaryButton(onShow) { Text("Show my SIM cards") }
  })
  val names = sims.map { "${it.subId}" to it.title() }
  fun chosen(sim: Int?) = "${sims.firstOrNull { it.subId == sim }?.subId}"
  return listOfNotNull(
    Setting("New chats go from", "dual sim card line number send") {
      SettingTitle("New chats go from")
      ChipChoice(null, listOf("null" to "Ask each time") + names, chosen(prefs.newSim)) { id -> PrefsStore.change { it.copy(newSim = id.toIntOrNull()) } }
    },
    if (registered) null else Setting("Answers go from", "dual sim card line number reply") {
      SettingTitle("Answers go from")
      ChipChoice(null, listOf("null" to "The SIM card they wrote to") + names, chosen(prefs.answerSim)) { id -> PrefsStore.change { it.copy(answerSim = id.toIntOrNull()) } }
    },
  )
}

private fun notifications(prefs: Prefs) = listOf(
  Setting("Sound and vibration", "ringtone tone notification silent lock screen") {
    val context = LocalContext.current
    SettingTitle("Sound and vibration", "One chat can have its own: tap its name at the top")
    SecondaryButton({ context.startActivity(Intent(PhoneSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(PhoneSettings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Open the phone's settings") }
  },
  Setting("Copy button for login codes", "otp one-time verification code notification") {
    SwitchRow("Copy button for login codes", prefs.copyButton, { on -> PrefsStore.change { it.copy(copyButton = on) } }, note = "In the notification of a text with a code")
  },
  Setting("Copy login codes by themselves", "otp automatic auto one-time verification code clipboard") {
    SwitchRow("Copy login codes by themselves", prefs.copyCodes, { on -> PrefsStore.change { it.copy(copyCodes = on) } }, note = "As soon as one arrives, ready to paste")
  },
)

@Composable
private fun LockSwitch() {
  val context = LocalContext.current
  val on by AppLock.on.collectAsStateWithLifecycle()
  var impossible by remember { mutableStateOf(false) }
  SwitchRow("App lock", on, { wanted ->
    impossible = wanted && !AppLock.isPossible(context)
    if (!impossible) AppLock.set(wanted)
  }, note = "Opens with your fingerprint, face or the phone's code")
  if (impossible) SettingsNote("Set a screen lock in the phone's settings first.", error = true)
}

/** The blocked numbers, or the blocked words: each goes with a tap, and more can be added. */
@Composable
private fun BlockedList(word: Boolean) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val all by Cloud.blocked.collectAsStateWithLifecycle()
  var adding by rememberSaveable { mutableStateOf(false) }
  val phone = remember { PhoneState.get(context) }
  if (word) SettingTitle("Blocked words", "Texts with one of these go to Spam, unless they are from a contact")
  else SettingTitle("Blocked numbers", "What they write goes to Spam without a sound")
  val shown = all.filter { it.word == word }
  if (shown.isNotEmpty()) ChipRow { shown.forEach { b -> RemovableChip(if (word) b.name else contactName(b.name), "Unblock", { scope.launch(Dispatchers.IO) { phone.unblock(b.key, word) } }) } }
  SecondaryButton({ adding = true }, icon = Icons.Outlined.Add) { Text(if (word) "Add a word" else "Add a number") }
  if (adding) {
    var typed by rememberSaveable { mutableStateOf("") }
    val name = typed.trim()
    // A sender's name ("BANK") can be blocked as well as a number.
    val key = if (word) TextFold.normalize(name) else addressKey(name)
    FormDialog(
      if (word) "Block a word" else "Block a number", "Block", enabled = if (word) key.length >= 2 else canReceive(name) || name.any { it.isLetter() },
      onConfirm = {
        adding = false
        scope.launch(Dispatchers.IO) { phone.block(Blocked(key, name, word)) }
      },
      onDismiss = { adding = false },
    ) { CocoTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(if (word) "Word" else "Number or sender's name") }) }
  }
}

/** On as soon as there is a server whose AI decides; before that the switch introduces it. */
@Composable
private fun SpamSwitch(registered: Boolean, onSetUp: () -> Unit) {
  val context = LocalContext.current
  val config = remember { CloudConfig(context) }
  val cloud = SharedCloud.sharedOrNull?.state?.collectAsStateWithLifecycle()?.value
  var wanted by remember { mutableStateOf(config.spamFilter) }
  fun want(on: Boolean) {
    config.spamFilter = on
    wanted = on
  }
  val turnOn = rememberFeature(FilteringSpam, onSetUp) { want(true) }
  val on = wanted && registered && cloud?.ai?.decide != AiChoice.Off
  SwitchRow("Spam filter", on, { if (it) turnOn() else want(false) }, note = "Checks texts from numbers you don't know. Spam goes to Spam without a sound.")
}

/** What of this phone the account has. */
@Composable
private fun ThisPhone(onShowSims: () -> Unit) {
  val context = LocalContext.current
  val config = remember { CloudConfig(context) }
  var tick by remember { mutableIntStateOf(0) } // re-read status
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(2_000)
      tick++
    }
  }
  @Suppress("UNUSED_EXPRESSION") tick
  val own = SimLines.own(context)
  SettingsNote(
    if (own.isEmpty()) "Lines: registering…"
    else "Lines: " + own.joinToString { if (it.subId >= 0) "SIM (sub ${it.subId})" else "SMS" },
  )
  if (!ForSims.granted(context)) SecondaryButton(onClick = onShowSims) { Text("Tell SIM cards apart") }
  Text(if (config.lastSyncAt > 0) "Last upload: ${formatTime(context, config.lastSyncAt)}" else "Uploading message history…")
  config.lastError?.let { SettingsNote("Last error: $it", error = true) }
  SecondaryButton(onClick = {
    CloudSync.registerLines(context)
    CloudSync.checkOutbox(context)
    CloudSync.pullChanges(context)
    message = "Sync started"
  }) { Text("Sync now") }
  message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
}
