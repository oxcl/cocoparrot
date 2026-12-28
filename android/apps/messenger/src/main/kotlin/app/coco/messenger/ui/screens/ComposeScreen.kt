package app.coco.messenger.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.items.FilterContact
import app.coco.core.onboarding.rememberAccess
import app.coco.core.ui.ChipRow
import app.coco.core.ui.ChoiceChip
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoListRow
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.CocoTopBar
import app.coco.core.ui.ConfirmDelete
import app.coco.core.ui.MessageComposer
import app.coco.core.ui.SheetRow
import app.coco.messenger.CocoApp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.cloud.Line
import app.coco.messenger.cloud.SimLines
import app.coco.messenger.cloud.addressKey
import app.coco.messenger.cloud.canReceive
import app.coco.messenger.cloud.contactSuggestions
import app.coco.messenger.data.PHONE
import app.coco.messenger.data.PrefsStore
import app.coco.messenger.data.contactName
import app.coco.messenger.sms.Scheduled
import app.coco.messenger.ui.ForContacts
import app.coco.messenger.ui.ForSims
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A SIM card, or a line of the account, a message can go from. */
private data class From(val id: Int, val name: String, val number: String? = null)

private fun Line.label() = "$name · $deviceName" + if (online) "" else " (offline)"

/**
 * A new message, as a chat whose people are still to be chosen: they stand at the top, the phone's contacts to pick from under
 * them, and once somebody is chosen what was written with them before. The bar at the bottom is every chat's. It goes from any line
 * the user may send from, on this phone or another; without an account from this phone. Left, it is a draft.
 */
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
  val appScope = (context.applicationContext as CocoApp).scope
  val registered by Cloud.registered.collectAsStateWithLifecycle()
  val allLines by Cloud.lines.collectAsStateWithLifecycle()
  val lines = allLines.filter { it.perms.send }
  var people by rememberSaveable { mutableStateOf(initialAddress.split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
  var typed by rememberSaveable { mutableStateOf("") }
  var body by rememberSaveable { mutableStateOf(initialBody) }
  val prefs by PrefsStore.current.collectAsStateWithLifecycle()
  // Where it can go from: the lines of the account, or this phone's SIM cards. Picked, or suggested; with more than one and neither, it is asked.
  var sims by remember { mutableStateOf(SimLines.discover(context)) }
  val from = if (registered) lines.map { From(it.id, it.label()) } else sims.map { From(it.subId, it.title(), it.number) }
  var picked by rememberSaveable(registered) { mutableStateOf(initialLine.takeIf { registered && it >= 0 }) }
  var suggested by remember(registered) { mutableStateOf<Int?>(null) }
  val chosen = (picked ?: suggested)?.takeIf { id -> from.any { it.id == id } } ?: from.singleOrNull()?.id
  val lineId = if (registered) chosen ?: -1 else PHONE
  val sim = chosen.takeIf { !registered }
  var askingFrom by rememberSaveable { mutableStateOf(false) }
  var sendAt by rememberSaveable { mutableStateOf<Long?>(null) }
  var goOn by rememberSaveable { mutableStateOf(false) }
  var busy by rememberSaveable { mutableStateOf(false) }
  var gone by rememberSaveable { mutableStateOf(false) }
  val pictures = rememberPickedPictures()
  val toField = remember { FocusRequester() }

  LaunchedEffect(registered) { if (registered) runCatching { Cloud.refreshLines(context) } }
  LaunchedEffect(people, registered, lines, sims) {
    val key = addressKey(people.joinToString(", "))
    suggested = if (!registered) Cloud.newSim(context, key)
    else Cloud.lists.value.values.flatMap { it.items }.firstOrNull { it.addressKey == key && lines.any { l -> l.id == it.lineId } }?.lineId
      ?: PrefsStore.current.value.newSim?.let { SimLines.lineFor(context, it) }
  }
  LaunchedEffect(Unit) { if (people.isEmpty()) toField.requestFocus() }

  fun add(address: String) {
    if (people.none { addressKey(it) == addressKey(address) }) people = people + address
    typed = ""
  }

  // As in every chat, what isn't sent stays as a draft. The one it was opened from goes when it was emptied.
  DisposableEffect(Unit) {
    onDispose {
      val to = people.joinToString(", ")
      val text = body.trim()
      if (!gone && !busy && to.isNotEmpty() && (text.isNotEmpty() || initialBody.isNotBlank()) && (text != initialBody.trim() || to != initialAddress)) {
        val line = lineId.takeIf { it >= 0 }
        appScope.launch { runCatching { Cloud.saveDraft(context, line, to, text) } }
      }
    }
  }
  var discarding by rememberSaveable { mutableStateOf(false) }
  val leave = { if (people.isEmpty() && (body.isNotBlank() || pictures.uris.isNotEmpty())) discarding = true else onBack() }
  BackHandler(people.isEmpty() && (body.isNotBlank() || pictures.uris.isNotEmpty())) { discarding = true }
  if (discarding) ConfirmDelete("Discard this message?", "It isn't to anybody yet, so it can't be kept as a draft.", onDismiss = { discarding = false }, action = "Discard", onConfirm = onBack)

  fun send(at: Long? = null) {
    if (busy) return
    if (canReceive(typed)) add(typed.trim())
    if (people.isEmpty() || typed.isNotBlank()) {
      Toast.makeText(context, if (people.isEmpty()) "Choose who it goes to" else "“$typed” isn't a phone number", Toast.LENGTH_LONG).show()
      toField.requestFocus()
      return
    }
    if (chosen == null && from.size > 1) {
      askingFrom = true
      sendAt = at
      return
    }
    if (registered && lines.none { it.id == lineId }) {
      Toast.makeText(context, "You can't send from any line yet", Toast.LENGTH_LONG).show()
      return
    }
    busy = true
    val address = people.joinToString(", ")
    scope.launch {
      runCatching {
        if (at == null) Scheduled.sendNow(context, lineId, address, body.trim(), pictures.uris, sim) else Scheduled.add(context, lineId, address, body.trim(), pictures.uris, at, sim)
      }.onSuccess {
        gone = true
        if (at != null && initialBody.isNotBlank()) Cloud.saveDraft(context, lineId, address, "")
        onSent(lineId, addressKey(address), address)
      }.onFailure {
        if (it is CancellationException) throw it
        Toast.makeText(context, "Couldn't send: ${it.message}", Toast.LENGTH_LONG).show()
      }
      busy = false
    }
  }
  var choosingTime by rememberSaveable { mutableStateOf(false) }
  if (choosingTime) SendLater(onPick = { choosingTime = false; send(it) }, onDismiss = { choosingTime = false })

  if (askingFrom) BottomSheet("Send from", onClose = { askingFrom = false }) {
    from.forEach { f -> SimRow(f.name, f.number, chosen = false) { picked = f.id; askingFrom = false; goOn = true } }
  }
  // Once what was picked is in place.
  LaunchedEffect(goOn) {
    if (goOn) {
      goOn = false
      send(sendAt)
    }
  }

  Scaffold(topBar = { CocoTopBar("New message", onBack = leave) }) { padding ->
    Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
      Recipients(people, { people = people - it }, typed, { new ->
        // A comma ends a number, as it does in an address book.
        if (new.endsWith(',') && canReceive(new.dropLast(1))) add(new.dropLast(1).trim()) else typed = new
      }, onDone = { if (canReceive(typed)) add(typed.trim()) }, toField)
      if (from.size > 1) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text("From", Modifier.padding(top = 14.dp, end = 12.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChipRow(Modifier.weight(1f)) { from.forEach { f -> ChoiceChip(f.name, f.id == chosen, { picked = f.id }) } }
      }
      val showSims = rememberAccess(ForSims) { sims = SimLines.discover(context) }
      if (!registered && !ForSims.granted(context) && SimLines.slots(context) > 1) SheetRow(Icons.Outlined.SimCard, "Choose the SIM card", onClick = showSims)
      HorizontalDivider(color = CocoTheme.colors.divider)
      Box(Modifier.weight(1f).fillMaxWidth()) {
        if (people.isEmpty() || typed.isNotBlank()) People(typed, chosen = people, onPick = ::add)
        else Before(lineId, people.joinToString(", "))
      }
      MessageComposer(
        body, { body = it }, "Message", onSend = { send() }, emoji = true, onHoldSend = { choosingTime = true }, enterSends = prefs.enterSends,
        onAttach = pictures.pick,
        attached = if (pictures.uris.isEmpty()) null else ({ PickedRow(pictures, Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) }),
      )
    }
  }
}

/** Who it goes to: those chosen, each with a cross, and a field for the next one. */
@Composable
private fun Recipients(people: List<String>, onRemove: (String) -> Unit, typed: String, onType: (String) -> Unit, onDone: () -> Unit, focus: FocusRequester) {
  val style = MaterialTheme.typography.bodyLarge
  val quiet = MaterialTheme.colorScheme.onSurfaceVariant
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
    Text("To", Modifier.padding(top = 14.dp, end = 12.dp), style = style, color = quiet)
    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
      people.forEach { p ->
        InputChip(selected = true, onClick = { onRemove(p) }, label = { Text(contactName(p)) }, trailingIcon = { Icon(Icons.Outlined.Close, "Remove", Modifier.size(18.dp)) })
      }
      BasicTextField(
        typed, onType, Modifier.weight(1f).widthIn(min = 140.dp).focusRequester(focus),
        textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface), singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { onDone() },
        decorationBox = { field ->
          Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (typed.isEmpty()) Text(if (people.isEmpty()) "Name or number" else "Add someone", style = style, color = quiet)
            field()
          }
        },
      )
    }
  }
}

/** The contacts and numbers that fit what is [typed], all of them before anything is. */
@Composable
private fun People(typed: String, chosen: List<String>, onPick: (String) -> Unit) {
  val context = LocalContext.current
  var found by remember { mutableStateOf<List<FilterContact>?>(null) }
  var names by remember { mutableStateOf(ForContacts.granted(context)) }
  val showNames = rememberAccess(ForContacts) { names = true }
  LaunchedEffect(typed, names) {
    found = contactSuggestions(context.applicationContext, typed.trim(), limit = 300).filter { canReceive(it.value) }
  }
  val keys = chosen.map(::addressKey).toSet()
  val shown = found.orEmpty().filter { addressKey(it.value) !in keys }
  val number = typed.trim().takeIf { canReceive(it) && it.count(Char::isDigit) >= 3 && shown.none { c -> addressKey(c.value) == addressKey(it) } }
  LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
    if (number != null) item(key = "number") { CocoListRow(title = "Send to $number", time = "", onClick = { onPick(number) }, wrap = true) }
    if (!names) item(key = "names") { SheetRow(Icons.Outlined.Contacts, "Show my contacts", onClick = showNames) }
    items(shown, key = { it.name + "\n" + it.value }) { c -> CocoListRow(title = c.name, time = "", onClick = { onPick(c.value) }, snippet = c.value.takeIf { it != c.name }, wrap = true, start = { CocoAvatar(c.name) }) }
    if (number == null && found?.isEmpty() == true && typed.isNotBlank()) item(key = "none") { Text("No contact with that name. You can type a number.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
  }
}

/** What was written with them so far, as their chat shows it. */
@Composable
private fun Before(lineId: Int, address: String) {
  val context = LocalContext.current
  val key = addressKey(address)
  var thread by remember(lineId, key) { mutableStateOf(Cloud.memorySnapshot(lineId, key)) }
  LaunchedEffect(lineId, key) {
    if (lineId < 0) return@LaunchedEffect
    try {
      thread = Cloud.thread(context, lineId, key, address)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Offline, or nothing was ever written: what is known stays.
    }
  }
  val messages = thread?.messages.orEmpty().asReversed()
  LazyColumn(Modifier.fillMaxSize(), reverseLayout = true, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    items(messages, key = { it.id }) { m -> Bubble(m.text, m.date, m.fromMe, state = m.status, sender = m.sender?.takeIf { !m.fromMe }?.let { contactName(it) }, attachments = m.attachments, fetch = m.fetch) }
  }
}
